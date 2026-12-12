# Export notes — what this checkout contains

This tree is a cleaned export of the alita-TV fork (`local.mitv.diagnostics`)
of [android-fps-overlay](https://github.com/libai4hao/android-fps-overlay)
(MIT; upstream revision `f2adb79c3a86a714e13f3efff8630561ab6229b5`, see
[FORK.md](../FORK.md)). Initialize `source/libGPUCounters` first. `./build.sh` builds the APK from
a fresh checkout; nothing is installed and no device is contacted by any
script.

## Included

- `app/` — overlay app sources (`local.mitv.diagnostics`) and manifest.
- `backend/` — root telemetry collector (`collector.sh`), collector Java
  (`src/alita/overlay/`), host tests (`tests/`), GPU counters probe
  (`gpu/src/`) with the pinned **original** Arm libGPUCounters (MIT,
  pinned `438edc2d42aa1d96e81c4a91875aa7d109544a0e`, unmodified; licenses and
  provenance in `../../source/libGPUCounters/LICENSE.md`,
  `third_party_licenses.txt`, `gpu/PROVENANCE.md`).
- `build.sh`, `build-gpu.sh` — offline build; `tests/run-tv-tests.sh`,
  `tests/tv/` — host-side tests.
- `README.md`, `CHANGELOG.md`, `docs/UPSTREAM_README.md` (original upstream
  description, preserved for provenance).

## Excluded from the source project (intentionally)

- Live-validation artifacts: captured device snapshots, logs, screenshots,
  APKs and earlier build outputs (ignored `validation/`, `build/`).
- Research evidence: RE notes, disassembly/baksmali dumps, search evidence
  (`research/`, `backend/evidence/`) and captured parser fixtures
  (`tests/fixtures/`) with their upstream shell/PowerShell test harnesses.
- Upstream mobile-only device scripts and helpers (`scripts/fpsd*`,
  `tools/*.ps1|cmd`) that are not part of the TV fork build; upstream docs
  describing them (`docs/architecture.md`, `testing.md`, `data-format.md`,
  `troubleshooting.md`, `build.md`) are likewise omitted — `UPSTREAM_README.md`
  keeps the original description.
- No git history, no device hostnames (generic `<tv>:5555` in examples), no
  signing keys (a fresh checkout regenerates a local debug keystore), no
  binaries.

References to the omitted artifacts were adapted in the docs; the vendor
whitelist fix is documented in comments in `backend/collector.sh`.
