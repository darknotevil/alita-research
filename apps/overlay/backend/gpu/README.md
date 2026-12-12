# backend/gpu — GPU hardware counters via original libGPUCounters

- `src/gpu_counters_probe.cpp` — standalone bounded probe (`info` = passive query,
  `sample` = bounded reader run with full teardown). JSON line schema, stale-data
  and denominator policy are documented in the probe source and in
  `../src/alita/overlay/GpuMonitor.java`.
- `../../../../source/libGPUCounters/` — ORIGINAL Arm libGPUCounters (MIT), pinned
  `438edc2d42aa1d96e81c4a91875aa7d109544a0e`, pinned unmodified; provenance in
  `PROVENANCE.md`.
- Build: `./build-gpu.sh` (host tests + arm32 armeabi-v7a/API-28 bionic artifact at
  `build/gpu/gpu_counters_probe`). No device commands are issued by any script here.
- Java bridge: `../src/alita/overlay/GpuCounters.java` (compiles against android.jar;
  host-tested with a SystemClock stub).
- Integrated HUD sampler: `../src/alita/overlay/GpuMonitor.java`; background
  bounded batches, stale-data rejection, parent-death cleanup. On the actual
  TV kbase negotiated API11.13, G52, and a working reader without `gpu_cycle`.
  HUD therefore shows measured Mcy/s and keeps GPU percentage unavailable.
  See `../../README.md` for the final integration behavior.

Nothing in this directory writes to the TV, enables counters by itself at build
time, or changes clocks. The probe's `sample` mode is instrumentation and must be
run deliberately by the parent collector.
