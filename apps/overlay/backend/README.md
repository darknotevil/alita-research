# Supervised alita telemetry collector

Entry point: `alita.overlay.Collector`, compiled to bundled `collector.dex`.
The app talks to the existing loopback ADB endpoint and runs, as root:

```text
su 0 sh <app-private>/files/collector/collector.sh <app-private>/files/collector/collector.dex
```

This is necessary because stock `su` is executable by root/shell, not ordinary app UIDs. It reuses the established project's local-ADB access model. No permission/SELinux changes are made by the collector.

The supervising shell owns an atomic lock and temporary XC PERF bit. It preserves the exact starting level, writes hexadecimal, verifies the write, and restores only if the current level still equals its owned level. A different boot permits clearing only known stale lock files, without restoring obsolete hardware state. Same-boot unknown ownership fails closed.

Collector control is line-oriented stdin: `PING` every two seconds, `STOP` for graceful exit. EOF also stops; no heartbeat for fifteen seconds or no progress for twelve seconds terminates the child. The shell's exit/signal trap restores owned diagnostics after child termination. The shell and Java code never change AFR, MEMC/PQ, clocks, timing tables, SurfaceFlinger state or boot scripts. `/proc/utopia_mdb/mvop` is never read.

Stdout is NDJSON with `type=sample`, schema1 and sequence/monotonic timestamps. Every metric contains `valid`, `value`, `sampled_elapsed_ms`, `source`, and optional `error`. Null is unavailable, never guessed60Hz.

Since app 0.1.6 the HUD does not persist this stream. It projects every sample to logcat as one bounded line (tag `TvDiag`, `app/src/local/mitv/diagnostics/LogLine.java`): same keys, values only, `null` plus `why` for unavailable fields, `t_` for a field's own sample instant. The verbose envelope above reaches the app only; run the collector directly and read its stdout when the full record or `collector_costs` is needed.

Metrics:

- CPU load uses counter deltas from `/proc/stat`; guest is not double-counted, idle and iowait are idle. First sample/reset yields unavailable.
- Four frequencies are cpufreq policy0..3, kHz. Temperatures come from MStar's `/proc/mstar_dvfs/temperature`, not absent generic thermal nodes. Do not infer four independent physical sensors.
- CPU voltage is `/proc/mstar_dvfs/voltage` SAR ADC feedback (`Det_*_avg`, mV, DVFS rail as measured, not the requested table value). The node shares a single-reader guard with the vendor DVFS daemon, so the collector retries transient EACCES; read-only.
- RAM fields are MemTotal/MemAvailable in kB; presentation should calculate total−available.
- UI synchronization is `SurfaceFlinger --dispsync` mPeriod, not per-app render FPS. XC IP/OP are rounded interrupt intervals, not a precise optical/fractional frequency.
- MEMC getter reflects `MtkTvConfig.getConfigValue` in the current picture/source context only. The JNI bootstrap/classpath reuses the device's own `MtkTvConfig` service via reflection; no setter is referenced. Negative vendor returns are invalid.
- DMS fields use the audited text-only `/proc/utopia_mdb/dms` path. It returned empty on passive tests, so these may be unavailable. Empty text is not replaced with invented DMS input/output or SWFRC status.
- Source video rate fallback is explicitly `video_source_millihz`, not DMS output. It reuses `metadata_readback.py`'s mmdisp user-space bridge reader: fresh unique PID, fresh maps, full mapped readable/non-device bounds, exact code guard at library+0x83e0, pointer table+0x16054, main-window state3, and advancingPTS between samples. Rate is invalid on the first sample, inactive/stopped/regressing PTS or any identity/read failure. No kernel memory is read.

Bridge guard provenance: constants were captured from the device's own `libvsyncbridge.so` (SHA256 `b5b67e9096f3441752bceba8ee064b3949bc9237ef1beb0b9b0bd054655c9fb0`). Guard bytes at0x83e0: `2de9f041adf56c7d0446c4480e46002e`.

DMS status: prior passive reads of the text endpoint (idle and during playback) returned empty, so the fields stay explicitly unavailable. These reads did not change TV state or interrupt playback; raw capture artifacts are not part of this export.

Offline verification: `CollectorMathTest.java` has18 counter/parser/probe controls, including guest/iowait, warmup/reset/zero deltas, OP vs OP1, missing fields, and maps whitespace parsing. Shell syntax and shellcheck pass. Parent live verification confirmed root NDJSON, active bridge FPS, native Device/marker1 preservation, STOP and app force-stop cleanup; menu/sleep/autostart were not tested because the TV is in use.


## Profiling own overhead

collector_costs is an additional NDJSON object, separate from user-facing metrics. Every stage records wall time, current main-thread CPU time and whole collector-process CPU delta. Stages are header, cpu, frequency, temperature, memory, xc, surfaceflinger, dms, bridge, and memc. Collection totals and interval process CPU percentage of one core are included. Whole-process CPU includes vendor background threads but not child-command CPU; child work can be estimated separately by the parent. Process counters have coarse accounting granularity; main-thread CPU uses nanoseconds.

Use settled samples after startup/JIT when attributing steady-state overhead. High stage wall with low thread CPU is blocking; high thread CPU locates main-thread work. Low collection process CPU but high interval process CPU points to background activity between samples. Instrumentation does not throttle or remove a metric, so it can establish evidence before an optimization.


## Overhead correction after live profiling

The parent measured approximately296.6ms of main-thread CPU for a single empty DMS proc read and approximately42ms in bridge mapping parsing. The collector now uses DmsTextProbe: an empty or failed DMS endpoint is read once per collector session, then suspended with explicit N/A/reason until collector restart. It does not initialize/open a vendor module to manufacture data. If a probe returns text, it is refreshed no more often than every two seconds; cached fields retain their original sampling timestamp.

The bridge still resolves fresh PID/maps and verifies code identity/mapped bounds; maps columns now use a manual whitespace lexer instead of compiling regexes per row. Anonymous five-column rows and paths containing spaces remain supported. Profiling fields remain enabled for comparison. These changes target the measured sources rather than blindly lowering all metric update rates. Reduced live CPU usage must be measured by the parent.


Live performance correction: an empty DMS read consumed approximately300ms of main-thread CPU. `DmsTextProbe` now suspends the endpoint after the first empty/error response in a session; it preserves unavailable values instead of polling. A working endpoint has a2s cadence with original timestamps. The maps parser is a manual whitespace lexer. `collector_costs` records per-stage wall/thread/process CPU and process interval cost, explicitly as a percentage of one core. Host tests now cover18 cases.

Background stdin is saved to fd3 before spawning app_process. Redirecting `<&0` on a POSIX asynchronous child alone inherits `/dev/null` and caused the first live child to exit cleanly before samples; the saved-fd3 regression is tested.


GPU telemetry keeps the Mali driver parameter in `gpu_freq_mhz` (DRV). An optional external diagnostic supplies `gpu_pll_mhz` from `/sys/module/alita_gpu_probe/parameters/pll_mhz` (PLL). This is the configured target and can stay nonzero when gated. The collector never loads a module. Missing, invalid or expired PLL readings fall back to DRV. Full view shows both on disagreement. Neither clock is a denominator for GPU load. The raw utilization parameter can stay at zero without tracking activity. The optional `/sys/module/alita_metrics/parameters/pm_ticks` provides monotonic nanoseconds, busy ticks and idle ticks. Each tick is 256 ns. The collector reports `gpu_load_pct` as 100 × Δbusy / (Δbusy + Δidle), using unsigned 32-bit deltas and rejecting intervals outside 0.1–5 s or totals differing by more than 5% from monotonic elapsed time. With PM selected, cycle-rate fields are unavailable. Without PM the vinstr path requires a validated hardware cycle denominator to report a percentage.

Full view also shows `cpu0_governor` and `cpu0_max_khz` from cpufreq policy0. Boost can exceed this policy ceiling. These fields and both GPU clock sources are in every collector sample and in the app's logcat line.
