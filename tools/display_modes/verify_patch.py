#!/usr/bin/env python3
"""Offline ELF invariants plus ARM/Thumb emulation, no device access.

Executes the patched hook/adapter, original addConfig instruction body and
original getDisplayConfigs. Allocation/map/string/log/vector-growth helper
calls use explicit host fixtures; the Android linker/service is not emulated.
"""
import argparse
import io
import json
from pathlib import Path
import struct
import sys

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
sys.path.insert(0, str(HERE / "deps"))
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB
from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_HOOK_CODE
from unicorn.arm_const import *
from build_patch import sha, PROFILES, DEFAULT_PERIOD_CHOICES, thumb_bl


def emulate(blob, manifest, bias, dimensions, dpi, preallocated=False):
    profile = PROFILES[manifest["original_sha256"]]
    assert profile["name"] == "live7403", "Emulation helper offsets are exact live7403 only"
    # Honor the declared default. Legacy manifests predate default_period_ns
    # and were always 60Hz-first; a 120Hz default is accepted only when the
    # field is explicitly declared and matches modes[0], which initConfigs
    # publishes as config0/default. Guards stay as strict as before: config0
    # must still hold exactly this period after the original constructor.
    default_period_ns = manifest.get("default_period_ns", 16666666)
    assert type(default_period_ns) is int and default_period_ns in DEFAULT_PERIOD_CHOICES, "default_period_ns must be integer 16666666 or 8333333"
    assert default_period_ns == manifest["modes"][0]["period_ns"], "default_period_ns must match modes[0]"
    rival_period_ns = 16666666 if default_period_ns == 8333333 else 8333333
    u = Uc(UC_ARCH_ARM, UC_MODE_THUMB)
    u.mem_map(bias, 0x60000)
    elf = ELFFile(io.BytesIO(blob))
    for segment in elf.iter_segments():
        if segment["p_type"] == "PT_LOAD":
            u.mem_write(bias + segment["p_vaddr"], segment.data())
    heap, stack = 0x30000000, 0x40000000
    u.mem_map(heap, 0x200000)
    u.mem_map(stack, 0x10000)
    u.mem_map(0x50000000, 0x1000)
    u.mem_write(0x50000000, bytes.fromhex("7047"))
    next_heap = heap + 0x1000
    def allocate(n):
        nonlocal next_heap
        address = next_heap
        next_heap += (n + 15) & ~15
        assert next_heap < heap + 0x200000
        return address
    def w32(address, value):
        u.mem_write(address, struct.pack("<I", value & 0xffffffff))
    def r32(address):
        return struct.unpack("<I", u.mem_read(address, 4))[0]
    def reg(n):
        return u.reg_read((UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3)[n])
    def ret(value=0):
        u.reg_write(UC_ARM_REG_R0, value)
        for r, v in ((UC_ARM_REG_R1, 0x11111111), (UC_ARM_REG_R2, 0x22222222),
                     (UC_ARM_REG_R3, 0x33333333), (UC_ARM_REG_R12, 0xcccccccc)):
            u.reg_write(r, v)
        u.reg_write(UC_ARM_REG_PC, u.reg_read(UC_ARM_REG_LR))
    # Apply ordinary RAM relocations needed by actual addConfig stack/log
    # loads. Unused external function/data pointers get mapped sentinels;
    # only documented helper calls below are intercepted.
    symbols = elf.get_section_by_name(".dynsym")
    guard = allocate(16)
    w32(guard, 0x13572468)
    for section in elf.iter_sections():
        if section["sh_type"] != "SHT_REL":
            continue
        for relocation in section.iter_relocations():
            kind = relocation["r_info_type"]
            destination = bias + relocation["r_offset"]
            addend = r32(destination)
            symbol = symbols.get_symbol(relocation["r_info_sym"])
            if kind == 23:  # R_ARM_RELATIVE
                w32(destination, bias + addend)
            elif kind in (2, 21, 22):
                value = bias + symbol["st_value"] if symbol["st_shndx"] != "SHN_UNDEF" else guard
                w32(destination, value + (addend if kind == 2 else 0))
            else:
                raise AssertionError(("unhandled relocation", kind))
    obj = allocate(1024)
    vtable = allocate(256)
    w32(obj, vtable)
    w32(vtable + 16, bias + profile["add_config"] + 1)
    w32(vtable + 20, bias + 0x22361)  # Original Primary vtable initConfigs
    w32(vtable + 72, bias + 0x238c9)  # Original setActiveConfig
    w32(vtable + 188, 0x50000101)  # refresh fixture must never be reached after patch
    if preallocated:
        vector = allocate(32 * 8)
        w32(obj + 0x9c, vector)
        w32(obj + 0xa0, vector)
        w32(obj + 0xa4, vector + 32 * 8)
    sp = stack + 0x8000
    u.mem_write(sp, struct.pack("<ii", *dpi))
    saved_regs = {UC_ARM_REG_R4: obj, UC_ARM_REG_R5: 0x55555555,
                  UC_ARM_REG_R6: 0x66666666, UC_ARM_REG_R7: 0x77777777,
                  UC_ARM_REG_R8: 0x88888888, UC_ARM_REG_R9: 0x99999999,
                  UC_ARM_REG_R10: 0xaaaaaaaa, UC_ARM_REG_R11: 0xbbbbbbbb}
    for r, value in saved_regs.items():
        u.reg_write(r, value)
    fp = {}
    for i, r in enumerate(range(UC_ARM_REG_D8, UC_ARM_REG_D15 + 1)):
        fp[r] = 0x1234567800000000 + i
        u.reg_write(r, fp[r])
    u.reg_write(UC_ARM_REG_SP, sp)
    u.reg_write(UC_ARM_REG_LR, 0x50000001)
    u.reg_write(UC_ARM_REG_R0, obj)
    u.reg_write(UC_ARM_REG_R1, dimensions[0])
    u.reg_write(UC_ARM_REG_R2, dimensions[1])
    u.reg_write(UC_ARM_REG_R3, rival_period_ns)  # consumed rival scalar must not reorder the declared default
    u.reg_write(UC_ARM_REG_R12, bias + profile["add_config"] + 1)
    calls, configs, helper_counts = [], [], {}
    refresh_fixture_calls = 0
    def helper(name):
        helper_counts[name] = helper_counts.get(name, 0) + 1
    returned = False
    stop_at = bias + manifest["hook"]["return_address"]
    def hook(uc, address, size, user):
        nonlocal returned, refresh_fixture_calls
        if address == stop_at:
            returned = True
            uc.emu_stop()
            return
        if address == 0x50000100:
            refresh_fixture_calls += 1
            w32(reg(1), rival_period_ns)
            ret()
            return
        offset = address - bias
        if offset == profile["add_config"]:
            assert uc.reg_read(UC_ARM_REG_SP) % 8 == 0
            args = [reg(i) for i in range(4)] + [r32(uc.reg_read(UC_ARM_REG_SP)), r32(uc.reg_read(UC_ARM_REG_SP) + 4)]
            calls.append(args)
        elif offset == 0x4747c:  # actual make_shared Thumb veneer -> ARM PLT1bdf0
            helper("make_shared")
            config, control = allocate(512), allocate(32)
            configs.append(config)
            w32(reg(0), config)
            w32(reg(0) + 4, control)
            ret(reg(0))
        elif offset == 0x4748c:  # actual unordered_map::operator[] veneer
            helper("map_index")
            key = r32(reg(1))
            assert 1 <= key <= 5
            ret(reg(0) - 8 + 0x100 + key * 4)
        elif offset == 0x4749c:  # toString: empty valid short string fixture
            helper("to_string")
            uc.mem_write(reg(0), b"\0" * 12)
            ret(reg(0))
        elif offset == 0x46d2c:  # constructor/addConfig logging veneer
            helper("log")
            ret()
        elif offset == 0x474ac:  # vector growth fixture, retaining actual ids/attrs
            helper("vector_grow")
            vector_obj, pair = reg(0), reg(1)
            begin, end, cap = [r32(vector_obj + i) for i in (0, 4, 8)]
            length = (end - begin) // 8
            assert begin == 0 and length == 0, "Only first empty-vector growth fixture implemented"
            begin = allocate(32 * 8)
            uc.mem_write(begin, bytes(uc.mem_read(pair, 8)))
            w32(vector_obj, begin)
            w32(vector_obj + 4, begin + 8)
            w32(vector_obj + 8, begin + 32 * 8)
            uc.mem_write(pair, b"\0" * 8)
            ret()
        elif offset == 0x4768c:  # getConfig(id), fixture keeps object alive in vector
            helper("get_config")
            target, requested_id = reg(0), reg(2)
            found = configs[requested_id] if requested_id < len(configs) else 0
            # A non-owning shared_ptr fixture avoids atomics/unwind-runtime
            # dependency; active selection and actual setActiveConfig run.
            w32(target, found)
            w32(target + 4, 0)
            ret(target)
        elif offset == 0x475ec:  # Config::getAttribute
            helper("get_attribute")
            assert 1 <= reg(1) <= 5
            ret(r32(reg(0) + 0x100 + reg(1) * 4))
        elif offset == 0x474dc:  # unrelated initConfigs map insertion fixture
            helper("config_map_insert")
            uc.mem_write(reg(0), b"\0" * 8)
            ret(reg(0))
        elif offset == 0x46e4c:  # unchanged invalid-attribute logging path fixture
            helper("invalid_attribute_log")
            ret()
        elif offset in (0x46d6c, 0x46cec, 0x46d5c):
            raise AssertionError(("unexpected failure/destructor route", hex(offset)))
    handle = u.hook_add(UC_HOOK_CODE, hook)
    u.emu_start(bias + manifest["hook"]["virtual_address"] + 1, 0, count=50000)
    assert returned and len(calls) == len(manifest["modes"])
    assert [c[3] for c in calls] == [m["period_ns"] for m in manifest["modes"]]
    assert all(c[:3] == [obj, *dimensions] and c[4:] == [v & 0xffffffff for v in dpi] for c in calls), calls
    assert u.reg_read(UC_ARM_REG_SP) == sp
    assert u.reg_read(UC_ARM_REG_R0) == vtable
    assert all(u.reg_read(r) == value for r, value in saved_regs.items())
    assert all(u.reg_read(r) == value for r, value in fp.items())
    attrs = [[r32(config + 0x100 + key * 4) for key in range(1, 6)] for config in configs]
    expected = [[*dimensions, mode["period_ns"], *[x & 0xffffffff for x in dpi]] for mode in manifest["modes"]]
    assert attrs == expected
    assert [r32(c + 4) for c in configs] == list(range(len(configs)))
    # Continue the original constructor's next virtual call, through the
    # unchanged initConfigs/setActiveConfig bodies; first Config must win.
    stop_at += 6
    returned = False
    u.emu_start(bias + manifest["hook"]["return_address"] + 1, 0, count=10000)
    assert returned
    assert r32(obj + 0xa8) == configs[0]
    assert r32(configs[0] + 4) == 0
    assert r32(configs[0] + 0x100 + 3 * 4) == default_period_ns
    assert (r32(obj + 0xd8), r32(obj + 0xdc)) == dimensions
    assert u.reg_read(UC_ARM_REG_SP) == sp
    # Execute actual Primary attribute API, including its delegation via the
    # real ARM PLT to the unchanged base attribute getter. Cover the scalar
    # cache equal and unequal to both the declared default and its rival; the
    # patched path must not consult that scalar or mutate any Config's period.
    api_outputs = []
    value_ptr = allocate(4)
    for cached in (rival_period_ns, default_period_ns):
        w32(obj + 4, cached)
        for config_id, config in enumerate(configs):
            for attribute in range(1, 6):
                w32(value_ptr, 0xdeadbeef)
                for r, value in ((UC_ARM_REG_R0, obj), (UC_ARM_REG_R1, config_id),
                                 (UC_ARM_REG_R2, attribute), (UC_ARM_REG_R3, value_ptr),
                                 (UC_ARM_REG_SP, sp), (UC_ARM_REG_LR, 0x50000001)):
                    u.reg_write(r, value)
                u.emu_start(bias + 0x26529, 0x50000000, count=5000)
                assert u.reg_read(UC_ARM_REG_R0) == 0
                assert r32(value_ptr) == expected[config_id][attribute - 1]
                assert r32(obj + 4) == cached
                if attribute == 3:
                    api_outputs.append(r32(value_ptr))
        for config_id, attribute in ((len(configs), 3), (0, 0), (0, 6)):
            w32(value_ptr, 0xdeadbeef)
            for r, value in ((UC_ARM_REG_R0, obj), (UC_ARM_REG_R1, config_id),
                             (UC_ARM_REG_R2, attribute), (UC_ARM_REG_R3, value_ptr),
                             (UC_ARM_REG_SP, sp), (UC_ARM_REG_LR, 0x50000001)):
                u.reg_write(r, value)
            u.emu_start(bias + 0x26529, 0x50000000, count=5000)
            assert u.reg_read(UC_ARM_REG_R0) == 1 and r32(value_ptr) == 0xdeadbeef
    assert refresh_fixture_calls == 0
    assert api_outputs == [m["period_ns"] for m in manifest["modes"]] * 2
    u.hook_del(handle)
    # Execute original getDisplayConfigs count-only and bounded enumeration.
    count_ptr, ids = allocate(4), allocate(128)
    def enumerate_configs(capacity, want_ids):
        w32(count_ptr, capacity)
        for r, value in ((UC_ARM_REG_R0, obj), (UC_ARM_REG_R1, count_ptr),
                         (UC_ARM_REG_R2, ids if want_ids else 0), (UC_ARM_REG_SP, sp),
                         (UC_ARM_REG_LR, 0x50000001)):
            u.reg_write(r, value)
        u.emu_start(bias + profile["get_configs"] + 1, 0x50000000, count=1000)
        assert u.reg_read(UC_ARM_REG_R0) == 0
        count = r32(count_ptr)
        return count, [r32(ids + 4 * i) for i in range(count)] if want_ids else None
    assert enumerate_configs(0, False)[0] == len(configs)
    assert enumerate_configs(32, True) == (len(configs), list(range(len(configs))))
    assert enumerate_configs(2, True) == (2, [0, 1])
    return {"bias": bias, "dimensions": list(dimensions), "dpi": list(dpi),
            "preallocated": preallocated, "default_period_ns": default_period_ns,
            "calls": len(calls), "attributes": attrs,
            "helper_fixtures": helper_counts, "getDisplayConfigs_count_ids_capacity": True,
            "original_constructor_initConfigs_selects_config0": True,
            "config0_period_ns": default_period_ns,
            f"original_constructor_initConfigs_selects_config0_period{default_period_ns}": True,
            "actual_primary_attribute_api_all_ids_all_attributes_cache_equal_unequal": True,
            "actual_primary_attribute_api_periods": api_outputs,
            "invalid_config_and_attribute_error_paths": True,
            "scalar_refresh_fixture_calls": refresh_fixture_calls,
            "callee_saved_and_d8_d15_preserved": True, "stack_aligned_and_restored": True}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("manifest", type=Path)
    a = p.parse_args()
    manifest = json.loads(a.manifest.read_text())
    original = (REPO / manifest["original_source"]).read_bytes()
    blob = (a.manifest.parent / manifest["artifact"]).read_bytes()
    assert sha(original) == manifest["original_sha256"] and sha(blob) == manifest["patched_sha256"]
    assert len(blob) == len(original) == manifest["file_size"]
    old, new = ELFFile(io.BytesIO(original)), ELFFile(io.BytesIO(blob))
    # All loaded metadata and instructions except three explicitly allowed
    # byte ranges must remain original; no added imports, relocations or W+X.
    hook, stub, rx = manifest["hook"], manifest["stub"], manifest["rx_segment"]
    ap = manifest["attribute_patch"]
    allowed = [(hook["file_offset"], hook["file_offset"] + 4),
               (stub["file_offset"], stub["file_offset"] + stub["size"]),
               (ap["file_offset"], ap["file_offset"] + ap["size"]),
               (rx["program_header_offset"] + 16, rx["program_header_offset"] + 24)]
    differences = [i for i, (x, y) in enumerate(zip(original, blob)) if x != y]
    assert all(any(start <= i < end for start, end in allowed) for i in differences)
    assert blob[hook["file_offset"]:hook["file_offset"] + 4] == thumb_bl(hook["virtual_address"], stub["virtual_address"])
    instruction = list(Cs(CS_ARCH_ARM, CS_MODE_THUMB).disasm(blob[hook["file_offset"]:hook["file_offset"] + 4], hook["virtual_address"]))
    assert len(instruction) == 1 and instruction[0].mnemonic == "bl" and int(instruction[0].op_str.lstrip("#"), 16) == stub["virtual_address"]
    attribute_instruction = list(Cs(CS_ARCH_ARM, CS_MODE_THUMB).disasm(blob[ap["file_offset"]:ap["file_offset"] + 2], ap["virtual_address"]))
    assert len(attribute_instruction) == 1 and attribute_instruction[0].mnemonic == "b"
    assert int(attribute_instruction[0].op_str.lstrip("#"), 16) == ap["branch_target"]
    for section in old.iter_sections():
        if section.name != ".text":
            assert section.data() == new.get_section_by_name(section.name).data(), section.name
    rx_new = list(new.iter_segments())[rx["index"]]
    assert rx_new["p_flags"] == 5
    assert rx_new["p_filesz"] == rx_new["p_memsz"] == stub["virtual_address"] + stub["size"]
    assert (rx_new["p_filesz"] + 4095) // 4096 == (rx["old_filesz"] + 4095) // 4096
    assert all(not (s["p_flags"] & 1 and s["p_flags"] & 2) for s in new.iter_segments() if s["p_type"] == "PT_LOAD")
    exidx = old.get_section_by_name(".ARM.exidx").data()
    assert struct.unpack_from("<I", exidx, len(exidx) - 4)[0] == 1, "Terminal cantunwind expected"
    dynsym = old.get_section_by_name(".dynsym")
    symbols = {symbol.name: symbol for symbol in dynsym.iter_symbols()}
    relocations = {r["r_offset"]: dynsym.get_symbol(r["r_info_sym"]).name
                   for r in old.get_section_by_name(".rel.dyn").iter_relocations()}
    vptr = symbols["_ZTV23HWCDisplayDevicePrimary"]["st_value"] + 8
    assert relocations[vptr + 16] == "_ZN16HWCDisplayDevice9addConfigEjjiii"
    assert relocations[vptr + 20] == "_ZN16HWCDisplayDevice11initConfigsEv"
    assert relocations[vptr + 72] == "_ZN16HWCDisplayDevice15setActiveConfigEj"
    declared_default = manifest.get("default_period_ns", 16666666)
    assert type(declared_default) is int and declared_default in DEFAULT_PERIOD_CHOICES and declared_default == manifest["modes"][0]["period_ns"], \
        "Manifest default_period_ns must be an explicit 16666666/8333333 choice matching modes[0]"
    cases = []
    for bias in (0x10000000, 0x20000000):
        for dimensions, dpi in (((1920, 1080), (0, 0)), ((1280, 720), (123456, -9876))):
            for preallocated in (False, True):
                cases.append(emulate(blob, manifest, bias, dimensions, dpi, preallocated))
    report = {
        "schema_version": 1,
        "artifact_sha256": sha(blob),
        "original_sha256": sha(original),
        "passed": True,
        "proof_scope": "Offline exact ELF + actual Thumb adapter/addConfig/getDisplayConfigs/constructor-continuation/initConfigs/setActiveConfig instruction execution with explicit allocation/map/string/log/vector-growth/getConfig/getAttribute helper fixtures; not Android linker/HAL runtime",
        "default_period_ns": declared_default,
        "modes": manifest["modes"],
        "undefined_symbols_unchanged": True,
        "dynamic_symbols_relocations_sections_unchanged_except_hook_text": True,
        "changes_only_explicit_hook_attribute_branch_cave_rx_size_fields": True,
        "no_new_writable_executable_mapping": True,
        "rx_same_mapped_page_no_load_overlap": True,
        "file_length_unchanged": True,
        "thumb_bl_target_verified": True,
        "terminal_cantunwind_preserved": True,
        "actual_primary_vtable_addConfig_initConfigs_setActiveConfig_slots_verified": True,
        "cases": cases,
        "limitations": ["No Android HAL/service loading test", "No unwind-through-adapter/OOM exception test",
                        "Allocator/map/vector-growth and non-owning getConfig fixtures do not prove libc++ allocation or refcount lifetimes",
                        "No display hardware timing change or measurement", "No app-specific mode choice test"],
    }
    report_path = a.manifest.parent / "verification.json"
    report_bytes = (json.dumps(report, indent=2) + "\n").encode()
    report_path.write_bytes(report_bytes)
    manifest["readiness"] = "offline_verified_not_live"
    manifest["verification"] = {"artifact_sha256": sha(blob), "report": report_path.name,
                                "report_sha256": sha(report_bytes)}
    a.manifest.write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps({"artifact_sha256": sha(blob), "cases": len(cases), "offline_verified": True}))


if __name__ == "__main__":
    main()
