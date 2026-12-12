/*
 * gpu_counters_probe — bounded standalone Mali GPU hardware-counter probe.
 *
 * Part of the alita TV diagnostics overlay project (local.mitv.diagnostics).
 * Built exclusively on the ORIGINAL Arm libGPUCounters, pinned unmodified at
 * source/libGPUCounters (MIT, pinned 438edc2d42aa1d96e81c4a91875aa7d109544a0e).
 *
 * Modes:
 *   info   — open /dev/maliN, negotiate kbase ABI, query product/layout/counters
 *            and passive clock-source candidates. No reader setup, no counter
 *            enabling, no writes of any kind.
 *   sample — create a vinstr hwcnt reader (enables hardware profiling counters:
 *            this is INSTRUMENTATION), take a bounded number of manual
 *            timestamped samples, then fully tear down. Bounded by sample
 *            count, per-dump poll timeout and a hard wall-clock deadline.
 *
 * Interval semantics: per-sample nanosecond interval comes from the kernel
 * reader timestamps (sample_metadata::timestamp_ns_end - timestamp_ns_begin,
 * CLOCK_MONOTONIC), not from the host sleep cadence. Vinstr buffers hold
 * per-interval values (counters are cleared per dump); no cumulative-buffer
 * subtraction is performed anywhere.
 *
 * Denominator policy (GPU active % of the sample interval):
 *   1. If the reader reports the gpu_cycle feature (per-sample GPU clock
 *      cycles since the last sample), utilization = gpu_active_cy / gpu_cycle
 *      uses two hardware cycle counters of the same interval and is the only
 *      percentage emitted with denominator_validated=true. The same counters
 *      yield an implied average GPU frequency (gpu_cycle / interval).
 *   2. Else, if the operator explicitly passed --clock-hz together with
 *      --clock-provenance, a percentage is emitted but marked
 *      denominator_validated=false and the provenance string is echoed.
 *   3. Else the percentage is null with a blocked_reason. The sysfs parameter
 *      mali_gpu_clock is read for reporting but NEVER used as a denominator
 *      automatically: on this driver build it is a static configuration
 *      value, not a live clock measurement.
 *
 * Cleanup: accumulation_stop + final-sample drain + RAII teardown of
 * sampler/instance/handle (the library closes and unmaps the reader).
 * /proc/self/fd counts are reported before setup and after teardown so the
 * caller can verify no descriptor leak.
 *
 * License: MIT.
 */

#include <algorithm>
#include <cerrno>
#include <cinttypes>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>

#include <dirent.h>
#include <poll.h>
#include <sys/prctl.h>
#include <unistd.h>

#include <memory>
#include <string>

#include <device/handle.hpp>
#include <device/hwcnt/block_extents.hpp>
#include <device/hwcnt/features.hpp>
#include <device/hwcnt/sample.hpp>
#include <device/hwcnt/sampler/manual.hpp>
#include <device/product_id.hpp>

/* Internal pinned headers: the only way to reach the kbase version, product
 * id and backend type negotiated by the original library. Vendored unmodified. */
#include "instance_impl.hpp"
#include "syscall/iface.hpp"

/* hwcpipe front-end types used ONLY for counter mapping/querying against the
 * original per-product counter tables (G52 = bifrost::g52 map). No hwcpipe
 * sampler object is created; sampling is done at the device level so the
 * per-dump wait can be bounded. */
#include <hwcpipe/counter_database.hpp>
#include <hwcpipe/sampler.hpp>

namespace {

constexpr const char *kSchema = "mitv.gpu-probe/1";
constexpr const char *kToolVersion = "1.0";
constexpr uint64_t kTailUserData = 0xF00DBABEu;

volatile sig_atomic_t g_stop = 0;

void on_signal(int) { g_stop = 1; }

/* ------------------------------------------------------------------ */
/* small helpers                                                       */
/* ------------------------------------------------------------------ */

uint64_t mono_ns() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<uint64_t>(ts.tv_sec) * 1000000000ull + static_cast<uint64_t>(ts.tv_nsec);
}

void emit_line(const std::string &line, FILE *out) {
    if (!out)
        return;
    fwrite(line.data(), 1, line.size(), out);
    fputc('\n', out);
    fflush(out);
}

std::string esc(const std::string &s) {
    std::string r;
    r.reserve(s.size() + 8);
    for (char c : s) {
        switch (c) {
        case '"': r += "\\\""; break;
        case '\\': r += "\\\\"; break;
        case '\n': r += "\\n"; break;
        case '\r': r += "\\r"; break;
        case '\t': r += "\\t"; break;
        default:
            if (static_cast<unsigned char>(c) < 0x20) {
                char buf[8];
                snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned>(static_cast<unsigned char>(c)));
                r += buf;
            } else {
                r += c;
            }
        }
    }
    return r;
}

std::string jstr(const std::string &key, const std::string &value) {
    return ",\"" + key + "\":\"" + esc(value) + "\"";
}

std::string jnum(const std::string &key, int64_t value) {
    char buf[32];
    snprintf(buf, sizeof(buf), "%" PRId64, value);
    return ",\"" + key + "\":" + buf;
}

std::string jbool(const std::string &key, bool value) {
    return ",\"" + key + "\":" + (value ? "true" : "false");
}

std::string jnull(const std::string &key) {
    return ",\"" + key + "\":null";
}

std::string jdbl(const std::string &key, double value) {
    char buf[64];
    snprintf(buf, sizeof(buf), "%.6f", value);
    return ",\"" + key + "\":" + buf;
}

std::string json_open(const char *type) {
    return std::string("{\"schema\":\"") + kSchema + "\",\"tool\":\"gpu_counters_probe\",\"version\":\"" + kToolVersion +
           "\",\"type\":\"" + type + "\"";
}

using hwcpipe::device::hwcnt::block_type;
using hwcpipe::device::ioctl_iface_type;

const char *iface_name(ioctl_iface_type t) {
    switch (t) {
    case ioctl_iface_type::jm_pre_r21: return "kbase_pre_r21_jm";
    case ioctl_iface_type::jm_post_r21: return "kbase_post_r21_jm";
    case ioctl_iface_type::csf: return "kbase_csf";
    case ioctl_iface_type::panthor: return "panthor";
    default: return "unknown";
    }
}

const char *block_type_name(block_type t) {
    switch (t) {
    case block_type::fe: return "fe";
    case block_type::tiler: return "tiler";
    case block_type::memory: return "memory";
    case block_type::core: return "core";
    case block_type::firmware: return "firmware";
    default: return "other";
    }
}

const char *product_name(hwcpipe::device::product_id pid) {
    switch (pid) {
    case hwcpipe::device::product_id::g31: return "g31";
    case hwcpipe::device::product_id::g51: return "g51";
    case hwcpipe::device::product_id::g52: return "g52";
    case hwcpipe::device::product_id::g57: return "g57";
    case hwcpipe::device::product_id::g71: return "g71";
    case hwcpipe::device::product_id::g72: return "g72";
    case hwcpipe::device::product_id::g76: return "g76";
    default: return "other";
    }
}

/* Concrete kbase instance type created by instance::create on this platform. */
using probe_instance = hwcpipe::device::instance_impl<hwcpipe::device::syscall::iface>;

/* Passive read of a small sysfs file. Reported for diagnostics only; never
 * used as a denominator by this tool. Returns empty string on error. */
std::string read_small_file(const char *path) {
    FILE *f = fopen(path, "rb");
    if (!f)
        return std::string();
    char buf[256] = {0};
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    while (n > 0 && (buf[n - 1] == '\n' || buf[n - 1] == ' '))
        n--;
    buf[n] = '\0';
    return std::string(buf);
}

/* Count entries in /proc/self/fd. The scan's own dirfd is included in every
 * scan consistently; only the difference between scans is meaningful. */
long fd_scan() {
    DIR *d = opendir("/proc/self/fd");
    if (!d)
        return -1;
    long count = 0;
    while (readdir(d) != nullptr)
        count++;
    closedir(d);
    return count;
}

struct probe_options {
    int device_number = 0;
    long samples = 5;
    long interval_ms = 1000;
    long wait_ms = 0; /* 0 = derive from interval */
    long max_runtime_ms = 120000;
    bool have_assumed_clock = false;
    double assumed_clock_hz = 0.0;
    const char *clock_provenance = "";
    const char *json_out_path = nullptr;
};

struct counter_entry {
    hwcpipe_counter counter;
    const char *short_name;
    block_type block;
    uint32_t offset;
    uint32_t shift;
    bool mapped;
};

counter_entry g_entries[] = {
    {MaliGPUActiveCy, "gpu_active_cy", block_type::fe, 0, 0, false},
    {MaliCoreActiveCy, "core_active_cy", block_type::core, 0, 0, false},
    {MaliFragActiveCy, "frag_active_cy", block_type::core, 0, 0, false},
    {MaliNonFragActiveCy, "nonfrag_active_cy", block_type::core, 0, 0, false},
};
constexpr size_t kNumEntries = sizeof(g_entries) / sizeof(g_entries[0]);

/* ------------------------------------------------------------------ */
/* info mode                                                           */
/* ------------------------------------------------------------------ */

int run_info(const probe_options &opt, FILE *out) {
    const uint64_t t0 = mono_ns();
    const long fds_before = fd_scan();

    {
        std::string line = json_open("header");
        line += jstr("mode", "info");
        line += jnum("t_monotonic_ns", static_cast<int64_t>(t0));
        line += jstr("instrumentation", "open+version+props only; no reader setup; no counter enabling");
        line += jbool("instrumentation_reader_setup", false);
        line += "}";
        emit_line(line, out);
    }

    std::error_code ec;
    auto hndl = hwcpipe::device::handle::create(opt.device_number);
    if (!hndl) {
        std::string line = json_open("error");
        line += jstr("stage", "open");
        line += jstr("error", "cannot open /dev/mali" + std::to_string(opt.device_number));
        line += "}";
        emit_line(line, out);
        return 3;
    }

    auto inst = hwcpipe::device::instance::create(*hndl, ec);
    if (ec || !inst) {
        std::string line = json_open("error");
        line += jstr("stage", "instance");
        line += jstr("error", ec ? ec.message() : "instance create returned null");
        line += "}";
        emit_line(line, out);
        return 3;
    }

    auto *impl = static_cast<probe_instance *>(inst.get());
    const auto pid = impl->get_product_id();
    const auto kver = impl->kbase_version();
    const auto constants = impl->get_constants();
    const auto extents = impl->get_hwcnt_block_extents();
    const auto iface = kver.type();

    {
        std::string line = json_open("info");
        line += jstr("device", "/dev/mali" + std::to_string(opt.device_number));
        line += jstr("backend_iface", iface_name(iface));
        line += jstr("product", product_name(pid));
        line += jnum("gpu_id", static_cast<int64_t>(constants.gpu_id));
        line += jnum("kbase_major", kver.major());
        line += jnum("kbase_minor", kver.minor());
        line += jnum("num_shader_cores", static_cast<int64_t>(constants.num_shader_cores));
        line += jnum("l2_slices", static_cast<int64_t>(constants.num_l2_slices));
        line += jnum("axi_bus_width", static_cast<int64_t>(constants.axi_bus_width));
        line += jnum("counters_per_block", static_cast<int64_t>(extents.counters_per_block()));
        line += jstr("values_type",
                     extents.values_type() == hwcpipe::device::hwcnt::sample_values_type::uint64 ? "uint64" : "uint32");
        for (size_t i = 0; i < static_cast<size_t>(hwcpipe::device::hwcnt::block_extents::num_block_types); ++i) {
            const auto bt = static_cast<block_type>(i);
            line += jnum(std::string("blocks_") + std::to_string(i) + "_" + block_type_name(bt),
                         static_cast<int64_t>(extents.num_blocks_of_type(bt)));
        }
        line += "}";
        emit_line(line, out);
    }

    /* Counter table for this product, straight from the original library. */
    {
        hwcpipe::detail::counter_database ddb;
        hwcpipe::counter_metadata meta;
        size_t listed = 0;
        std::string names = "[";
        for (hwcpipe_counter counter : ddb.get_counters_for_gpu(pid)) {
            if (ddb.describe_counter(counter, meta))
                continue;
            if (listed)
                names += ",";
            names += "\"" + esc(meta.name) + "\"";
            listed++;
        }
        names += "]";
        std::string line = json_open("counters");
        line += jnum("count", static_cast<int64_t>(listed));
        line += ",\"names\":" + names;
        line += "}";
        emit_line(line, out);
    }

    /* Passive clock-source candidates: reported, never trusted. */
    {
        std::string line = json_open("clock_candidates");
        line += jstr("mali_gpu_clock_param", read_small_file("/sys/module/mali_kbase/parameters/mali_gpu_clock"));
        line += jstr("note", "static driver configuration parameter, not a live clock measurement; never auto-used as denominator");
        line += "}";
        emit_line(line, out);
    }

    inst.reset();
    hndl.reset();
    {
        const long fds_after = fd_scan();
        std::string line = json_open("cleanup");
        line += jnum("fd_scan_before", fds_before);
        line += jnum("fd_scan_after", fds_after);
        line += jbool("handles_closed", true);
        line += "}";
        emit_line(line, out);
    }

    {
        std::string line = json_open("summary");
        line += jbool("ok", true);
        line += jstr("stop_reason", "completed");
        line += "}";
        emit_line(line, out);
    }
    return 0;
}

/* ------------------------------------------------------------------ */
/* sample mode                                                         */
/* ------------------------------------------------------------------ */

/* Read one hardware counter entry out of a sample by summing matching blocks.
 * Mirrors the original hwcpipe front-end fill_sample_buffer() summation. */
uint64_t extract_entry(const counter_entry &e, hwcpipe::device::hwcnt::sample &smp, bool values64) {
    uint64_t sum = 0;
    for (auto &block : smp.blocks()) {
        if (block.type != e.block)
            continue;
        const auto *base = static_cast<const uint8_t *>(block.values);
        uint64_t raw = 0;
        if (values64) {
            uint64_t v = 0;
            memcpy(&v, base + static_cast<size_t>(e.offset) * sizeof(uint64_t), sizeof(v));
            raw = v;
        } else {
            uint32_t v = 0;
            memcpy(&v, base + static_cast<size_t>(e.offset) * sizeof(uint32_t), sizeof(v));
            raw = v;
        }
        sum += raw << e.shift;
    }
    return sum;
}

int run_sample(const probe_options &opt, FILE *out) {
    const uint64_t deadline_ns = mono_ns() + static_cast<uint64_t>(opt.max_runtime_ms) * 1000000ull;
    const long wait_ms = opt.wait_ms > 0 ? opt.wait_ms : std::max(opt.interval_ms * 2, 250L);

    const uint64_t t0 = mono_ns();
    const long fds_before = fd_scan();

    {
        std::string line = json_open("header");
        line += jstr("mode", "sample");
        line += jnum("t_monotonic_ns", static_cast<int64_t>(t0));
        line += jnum("samples", opt.samples);
        line += jnum("interval_ms", opt.interval_ms);
        line += jnum("wait_ms", wait_ms);
        line += jnum("max_runtime_ms", opt.max_runtime_ms);
        line += jstr("instrumentation",
                     "hwcnt reader setup enables GPU profiling counters; bounded run; full teardown at end");
        line += jbool("instrumentation_reader_setup", true);
        line += "}";
        emit_line(line, out);
    }

    std::error_code ec;
    auto hndl = hwcpipe::device::handle::create(opt.device_number);
    if (!hndl) {
        std::string line = json_open("error");
        line += jstr("stage", "open");
        line += jstr("error", "cannot open /dev/mali" + std::to_string(opt.device_number));
        line += "}";
        emit_line(line, out);
        return 3;
    }
    auto inst = hwcpipe::device::instance::create(*hndl, ec);
    if (ec || !inst) {
        std::string line = json_open("error");
        line += jstr("stage", "instance");
        line += jstr("error", ec ? ec.message() : "instance create returned null");
        line += "}";
        emit_line(line, out);
        return 3;
    }
    auto *impl = static_cast<probe_instance *>(inst.get());
    const auto pid = impl->get_product_id();
    const auto extents = impl->get_hwcnt_block_extents();
    const bool values64 = extents.values_type() == hwcpipe::device::hwcnt::sample_values_type::uint64;

    /* Map counters with the ORIGINAL per-product tables (validates G52 offsets). */
    hwcpipe::sampler_config cfg(pid, opt.device_number);
    size_t mapped = 0;
    for (size_t i = 0; i < kNumEntries; ++i) {
        ec = cfg.add_counter(g_entries[i].counter);
        if (ec) {
            std::string line = json_open("counter_unsupported");
            line += jstr("counter", g_entries[i].short_name);
            line += jstr("error", ec.message());
            line += "}";
            emit_line(line, out);
            g_entries[i].mapped = false;
            continue;
        }
        g_entries[i].mapped = true;
        const auto &addr = const_cast<hwcpipe::sampler_config &>(cfg)
                               .get_valid_counters()
                               .find(g_entries[i].counter)
                               ->definition.get_address();
        g_entries[i].block = addr.block_type;
        g_entries[i].offset = addr.offset;
        g_entries[i].shift = addr.shift;
        mapped++;
    }
    if (mapped == 0) {
        std::string line = json_open("error");
        line += jstr("stage", "mapping");
        line += jstr("error", "no requested counter is supported by this product");
        line += "}";
        emit_line(line, out);
        return 4;
    }
    {
        std::string line = json_open("mapping");
        line += jnum("mapped", static_cast<int64_t>(mapped));
        for (size_t i = 0; i < kNumEntries; ++i) {
            if (!g_entries[i].mapped)
                continue;
            line += ",\"" + std::string(g_entries[i].short_name) + "\":{\"block\":\"" + block_type_name(g_entries[i].block) +
                    "\",\"offset\":" + std::to_string(g_entries[i].offset) +
                    ",\"shift\":" + std::to_string(g_entries[i].shift) + "}";
        }
        line += "}";
        emit_line(line, out);
    }

    auto cfg_list = cfg.build_backend_config_list();

    const long fds_before_reader = fd_scan();
    auto sampler = std::make_unique<hwcpipe::device::hwcnt::sampler::manual>(*impl, cfg_list.data(), cfg_list.size());
    if (!sampler || !*sampler) {
        std::string line = json_open("error");
        line += jstr("stage", "reader_setup");
        line += jstr("error", "hwcnt reader setup failed; counters were not enabled");
        line += "}";
        emit_line(line, out);
        return 4;
    }
    hwcpipe::device::hwcnt::reader &reader = sampler->get_reader();
    const auto features = reader.get_features();
    {
        std::string line = json_open("reader");
        line += jnum("fd", reader.get_fd());
        line += jbool("has_gpu_cycle", features.has_gpu_cycle);
        line += jbool("has_sc_cycle", features.has_sc_cycle);
        line += jbool("overflow_behavior_defined", features.overflow_behavior_defined);
        line += jbool("has_stretched_flag", features.has_stretched_flag);
        line += "}";
        emit_line(line, out);
    }

    ec = sampler->accumulation_start();
    if (ec) {
        std::string line = json_open("error");
        line += jstr("stage", "accumulation_start");
        line += jstr("error", ec.message());
        line += "}";
        emit_line(line, out);
        sampler.reset(); /* RAII teardown */
        return 4;
    }

    long emitted = 0;
    long timeouts = 0;
    long consecutive_timeouts = 0;
    long flagged_error = 0;
    long flagged_stretched = 0;
    const char *stop_reason = "completed";

    auto read_and_emit = [&](uint64_t user_data, bool tail) -> bool {
        std::error_code sec;
        hwcpipe::device::hwcnt::sample smp(reader, sec);
        if (sec) {
            std::string line = json_open("sample_error");
            line += jstr("error", sec.message());
            line += "}";
            emit_line(line, out);
            return false;
        }
        const auto &md = smp.get_metadata();
        if (md.flags.error)
            flagged_error++;
        if (md.flags.stretched)
            flagged_stretched++;

        uint64_t vals[kNumEntries] = {0, 0, 0, 0};
        for (size_t i = 0; i < kNumEntries; ++i)
            if (g_entries[i].mapped)
                vals[i] = extract_entry(g_entries[i], smp, values64);

        const uint64_t begin = md.timestamp_ns_begin;
        const uint64_t end = md.timestamp_ns_end;
        const bool interval_ok = end >= begin && end > 0;
        const uint64_t interval_ns = interval_ok ? (end - begin) : 0;
        const uint64_t gpu_cycle = md.gpu_cycle;
        const uint64_t sc_cycle = md.sc_cycle;
        const bool has_cycles = features.has_gpu_cycle && gpu_cycle != 0;

        std::string line = json_open("sample");
        line += jnum("seq", static_cast<int64_t>(emitted + 1));
        line += jnum("user_data", static_cast<int64_t>(user_data));
        line += jbool("tail", tail);
        line += jnum("t_begin_ns", static_cast<int64_t>(begin));
        line += jnum("t_end_ns", static_cast<int64_t>(end));
        line += jbool("interval_valid", interval_ok);
        line += jnum("interval_ns", static_cast<int64_t>(interval_ns));
        line += jnum("gpu_active_cy", static_cast<int64_t>(vals[0]));
        line += jnum("core_active_cy", static_cast<int64_t>(vals[1]));
        line += jnum("frag_active_cy", static_cast<int64_t>(vals[2]));
        line += jnum("nonfrag_active_cy", static_cast<int64_t>(vals[3]));
        if (has_cycles) {
            line += jbool("gpu_cycle_present", true);
            line += jnum("gpu_cycle", static_cast<int64_t>(gpu_cycle));
        } else {
            line += jbool("gpu_cycle_present", false);
            line += jnull("gpu_cycle");
        }
        if (features.has_sc_cycle && sc_cycle != 0)
            line += jnum("sc_cycle", static_cast<int64_t>(sc_cycle));
        else
            line += jnull("sc_cycle");
        line += jbool("flag_error", md.flags.error != 0);
        line += jbool("flag_stretched", md.flags.stretched != 0);

        if (interval_ok && interval_ns > 0) {
            const double rate = static_cast<double>(vals[0]) * 1e9 / static_cast<double>(interval_ns);
            line += jdbl("gpu_active_cy_per_s", rate);
            if (has_cycles) {
                /* VALIDATED denominator: hardware cycle counter, same interval. */
                const double util = 100.0 * static_cast<double>(vals[0]) / static_cast<double>(gpu_cycle);
                const double freq = static_cast<double>(gpu_cycle) * 1e9 / static_cast<double>(interval_ns);
                line += jdbl("gpu_active_pct", util);
                line += jstr("denominator", "gpu_cycle_hw_counter");
                line += jbool("denominator_validated", true);
                line += jdbl("implied_gpu_freq_hz", freq);
            } else if (opt.have_assumed_clock && opt.assumed_clock_hz > 0.0) {
                const double cycles_possible =
                    opt.assumed_clock_hz * static_cast<double>(interval_ns) / 1e9;
                const double util =
                    cycles_possible > 0.0 ? 100.0 * static_cast<double>(vals[0]) / cycles_possible : 0.0;
                line += jdbl("gpu_active_pct", util);
                line += jstr("denominator", "operator_clock");
                line += jbool("denominator_validated", false);
                line += jstr("clock_provenance", opt.clock_provenance);
            } else {
                line += jnull("gpu_active_pct");
                line += jnull("denominator");
                line += jbool("denominator_validated", false);
                line += jstr("blocked_reason",
                             "no measured GPU frequency source: reader lacks gpu_cycle feature and no operator clock provenance given");
            }
        } else {
            line += jnull("gpu_active_cy_per_s");
            line += jnull("gpu_active_pct");
            line += jnull("denominator");
            line += jbool("denominator_validated", false);
            line += jstr("blocked_reason", "kernel timestamps regressed or empty");
        }
        line += "}";

        emit_line(line, out);
        emitted++;
        return true;
    };

    for (long i = 0; i < opt.samples && !g_stop; ++i) {
        if (mono_ns() + static_cast<uint64_t>(opt.interval_ms) * 1000000ull > deadline_ns) {
            stop_reason = "deadline";
            break;
        }
        ec = sampler->request_sample(static_cast<uint64_t>(i));
        if (ec) {
            stop_reason = "request_sample_failed";
            std::string line = json_open("error");
            line += jstr("stage", "request_sample");
            line += jstr("error", ec.message());
            line += "}";
            emit_line(line, out);
            break;
        }
        /* Bounded wait: never block indefinitely on the reader. */
        int rc;
        {
            pollfd pfd{reader.get_fd(), POLLIN, 0};
            do {
                const uint64_t now = mono_ns();
                const uint64_t left = deadline_ns > now ? deadline_ns - now : 0;
                const int to = static_cast<int>(
                    std::min<uint64_t>(static_cast<uint64_t>(wait_ms), left / 1000000ull));
                if (to <= 0) {
                    rc = 0;
                    break;
                }
                rc = poll(&pfd, 1, to);
            } while (rc < 0 && errno == EINTR && !g_stop);
        }

        if (g_stop) {
            stop_reason = "signal";
            break;
        }
        if (rc <= 0) {
            timeouts++;
            consecutive_timeouts++;
            if (rc == 0) {
                std::string line = json_open("timeout");
                line += jnum("seq_expected", i);
                line += "}";
                emit_line(line, out);
            }
            if (consecutive_timeouts >= 3) {
                stop_reason = "consecutive_timeouts";
                break;
            }
            continue;
        }
        consecutive_timeouts = 0;
        if (!read_and_emit(static_cast<uint64_t>(i), false)) {
            stop_reason = "sample_error";
            break;
        }
        if (flagged_error > 0) {
            stop_reason = "error_flag";
            break;
        }
        /* Sleep out the remainder of the interval, interruptibly. */
        const uint64_t target = t0 + static_cast<uint64_t>(i + 1) * static_cast<uint64_t>(opt.interval_ms) * 1000000ull;
        while (!g_stop) {
            const uint64_t now = mono_ns();
            if (now >= target || now >= deadline_ns)
                break;
            timespec ts{};
            const uint64_t left = std::min(target, deadline_ns) - now;
            ts.tv_sec = static_cast<time_t>(left / 1000000000ull);
            ts.tv_nsec = static_cast<long>(left % 1000000000ull);
            if (nanosleep(&ts, nullptr) == 0)
                break;
        }
    }

    if (g_stop && std::string(stop_reason) == "completed")
        stop_reason = "signal";

    /* Tail sample: accumulation_stop requests a final dump of the last
     * interval; drain it so nothing is left pending in the kernel ring. */
    bool tail_ok = false;
    if (!g_stop && std::string(stop_reason) != "request_sample_failed") {
        std::error_code sec = sampler->accumulation_stop(kTailUserData);
        if (!sec) {
            pollfd pfd{reader.get_fd(), POLLIN, 0};
            int rc;
            do {
                rc = poll(&pfd, 1, 2000);
            } while (rc < 0 && errno == EINTR && !g_stop);
            if (rc > 0 && !g_stop)
                tail_ok = read_and_emit(kTailUserData, true);
        } else {
            std::string line = json_open("error");
            line += jstr("stage", "accumulation_stop");
            line += jstr("error", sec.message());
            line += "}";
            emit_line(line, out);
        }
    }

    /* RAII teardown: reader fd closed + mapped buffers released by the library. */
    sampler.reset();
    inst.reset();
    hndl.reset();

    const long fds_after = fd_scan();
    const uint64_t t1 = mono_ns();

    {
        std::string line = json_open("summary");
        line += jnum("samples_ok", emitted);
        line += jnum("timeouts", timeouts);
        line += jnum("flag_error", flagged_error);
        line += jnum("flag_stretched", flagged_stretched);
        line += jbool("tail_sample_emitted", tail_ok);
        line += jstr("stop_reason", stop_reason);
        line += jnum("runtime_ms", static_cast<int64_t>((t1 - t0) / 1000000ull));
        line += jnum("fd_scan_before", fds_before);
        line += jnum("fd_scan_reader_attached", fds_before_reader);
        line += jnum("fd_scan_after", fds_after);
        line += jbool("fd_leak_detected", fds_after > fds_before);
        line += jbool("sampler_destroyed", true);
        line += jstr("counter_release_note",
                     "reader close releases the vinstr session and its buffers by library destructor");
        line += "}";
        emit_line(line, out);
    }

    if (std::string(stop_reason) == "completed" && fds_after <= fds_before)
        return 0;
    if (emitted > 0)
        return 5;
    return 4;
}

/* ------------------------------------------------------------------ */

void usage(FILE *f) {
    fprintf(f,
            "usage:\n"
            "  gpu_counters_probe info [--device N]\n"
            "  gpu_counters_probe sample --samples N --interval-ms MS [--wait-ms MS]\n"
            "      [--clock-hz HZ --clock-provenance TEXT] [--max-runtime-ms MS]\n"
            "      [--device N] [--json-out FILE]\n"
            "modes: info = query only (no counter enabling); sample = bounded reader+counters run\n");
}

} /* namespace */

int main(int argc, char **argv) {
    signal(SIGINT, on_signal);
    signal(SIGTERM, on_signal);
    signal(SIGPIPE, SIG_IGN);
    // The collector can halt or be killed without running Java finally blocks.
    // Close this reader promptly on parent death as well as on normal STOP.
    const pid_t parent = getppid();
    if (prctl(PR_SET_PDEATHSIG, SIGTERM) != 0 || getppid() != parent)
        return 3;

    if (argc < 2) {
        usage(stderr);
        return 2;
    }

    probe_options opt;
    const std::string mode = argv[1];

    for (int i = 2; i < argc; ++i) {
        std::string a = argv[i];
        auto need = [&](const char *what) -> const char * {
            if (i + 1 >= argc) {
                fprintf(stderr, "missing value for %s\n", what);
                exit(2);
            }
            return argv[++i];
        };
        if (a == "--device") {
            opt.device_number = atoi(need("--device"));
        } else if (a == "--samples") {
            opt.samples = atol(need("--samples"));
        } else if (a == "--interval-ms") {
            opt.interval_ms = atol(need("--interval-ms"));
        } else if (a == "--wait-ms") {
            opt.wait_ms = atol(need("--wait-ms"));
        } else if (a == "--max-runtime-ms") {
            opt.max_runtime_ms = atol(need("--max-runtime-ms"));
        } else if (a == "--clock-hz") {
            opt.assumed_clock_hz = atof(need("--clock-hz"));
            opt.have_assumed_clock = opt.assumed_clock_hz > 0.0;
        } else if (a == "--clock-provenance") {
            opt.clock_provenance = need("--clock-provenance");
        } else if (a == "--json-out") {
            opt.json_out_path = need("--json-out");
        } else {
            fprintf(stderr, "unknown option %s\n", a.c_str());
            usage(stderr);
            return 2;
        }
    }

    if (mode == "sample") {
        /* Coherence: an assumed clock without provenance is refused. */
        if (opt.have_assumed_clock && (opt.clock_provenance == nullptr || opt.clock_provenance[0] == '\0')) {
            fprintf(stderr, "--clock-hz requires --clock-provenance\n");
            return 2;
        }
        if (opt.samples < 1 || opt.samples > 100000) {
            fprintf(stderr, "--samples out of range\n");
            return 2;
        }
        if (opt.interval_ms < 10 || opt.interval_ms > 60000) {
            fprintf(stderr, "--interval-ms out of range\n");
            return 2;
        }
        const long budget = opt.samples * opt.interval_ms + 5000;
        if (opt.max_runtime_ms <= 0 || opt.max_runtime_ms > 3600000)
            opt.max_runtime_ms = 120000;
        if (budget > opt.max_runtime_ms) {
            fprintf(stderr, "samples*interval exceeds --max-runtime-ms; refuse unbounded run\n");
            return 2;
        }
    }

    FILE *out = stdout;
    if (opt.json_out_path) {
        out = fopen(opt.json_out_path, "wb");
        if (!out) {
            fprintf(stderr, "cannot open json-out\n");
            return 2;
        }
    }

    int rc;
    if (mode == "info")
        rc = run_info(opt, out);
    else if (mode == "sample")
        rc = run_sample(opt, out);
    else {
        usage(stderr);
        rc = 2;
    }

    if (out != stdout)
        fclose(out);
    return rc;
}
