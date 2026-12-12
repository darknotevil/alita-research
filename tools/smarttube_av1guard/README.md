# SmartTube AV1 superblock-row guard (prototype)

Targets the **official SmartTube beta 32.70 ARMv7 APK** and alita's
`Build.HARDWARE=m7642` on Android 9. Produces a separate app:
`org.smarttube.beta.av1guard`, launcher label **SmartTube AV1 Guard**.

## Intended behavior

This prototype implements a **conservative 17-row filter**, not an exact model
of current M7642 capabilities. Live 2026-11-06 tests established that 4K SB64 with
the encoder's `enable-ref-frame-mvs=0` can decode 24/24 frames correctly; all-intra
SB64 is also clean. The parser/filter has **not** been updated to recognize this
exception and would reject those samples too. Current evidence and limitations:
[AV1 ref-MV matrix](../../RESULTS.md).

The existing implementation's decisions remain:

| Sequence | Decision |
|---|---|
| 3840×2160, SB128 (17 rows) | Keep 4K AV1 |
| 3840×2160, SB64 (34 rows) | Reject this initialization, choose highest available AV1 at height ≤1088 |
| 2560×1440, SB64 (23 rows) | Same per-stream fallback |
| 1920×1080, SB64 (17 rows) | Keep AV1 |
| Missing/unparseable sequence above height 1088 | Conservative AV1-only fallback for this stream |
| No compatible AV1 alternative | Explain and stop; no automatic switch to VP9/AVC |
| Other hardware | Original behavior |

This is **not a global 1080p AV1 cap**. It permits 4K SB128 and makes a temporary
selection only when a specific stream exceeds the row budget. SmartTube already
clears its temporary format on a new video. It does not fix SB64 4K decoding.
The condition uses sequence max height as a conservative bound, accounting for
streams whose coded frame size can change.

## Hook locations and SABR

The installed app's `AtomParsers.parseVideoSampleEntry` recognizes the MP4 `av1C`
box but discards its sequence data instead of populating AV1 initializationData.
Checking only `Format.initializationData` therefore would miss the signal.

We hook the AV1 box branch directly, before a decoder receives the incompatible
stream. SABR passes its MP4 initialization segments through this same parser.
A typed `RowLimitException` passes through the loader (ParserException is fatal,
not a network retry); a second hook in ErrorFixerController handles just that
exception. It chooses a compatible AV1 track and uses SmartTube's existing engine
restart. Normal network/codec error handling is left intact. No bitstream bytes
are changed, and the parser cursor is restored after checking.

Gate uses hardware identity, **not Build.MODEL**, so the separate MIBOX4 spoof
for original YouTube does not disable it. This prototype assumes the normal
hardware AV1 decoder on m7642; forced software AV1 playback is not its target.
WebM/MKV and in-band sequence changes without a new MP4 initialization segment
are not currently covered.

## Status — 2026-11-06

The new headless codec tests validate decoder behavior, **not this APK**. It
remains uninstalled and runtime-unverified; there is no new firmware/stream fix.

- Java parser and recovery tests pass on host.
- Tested real YouTube av1C for `dFo6XV4pWB0`, itag 401, lastModified
  `1792522128446432`: 3840×2160, SB64, 34 rows.
- Real local 1080p SB64 and 2160p SB128 controls pass parsing checks.
- Tests cover 1088/1089 boundaries, timing/decoder models, multiple operating
  points, reduced still headers, OBU extensions, truncation, unknown configs,
  scoped hardware behavior, AV1-only selection and bounded same-format recovery.
- APK assembled, signed and inspected: distinct package/permissions/authorities,
  correct launcher label, injected parser call present in final DEX, helper DEX
  contains no test stubs. resources.arsc preserved byte-for-byte.
- `verify_dex.py` resolves all 18 injected app method/field references against
  the actual original APK, including inherited interface methods, independently
  of the compile-time stubs. No unresolved app references.
- Reviewed SABR propagation: ParserException receives fatal/no-retry handling;
  normal engine restart does not call onNewVideo, so the temporary format survives
  until restoreVideoFormat. Runtime verification remains required.
- Added same-format recovery protection when format IDs are missing; regression
  included in the host harness. Latest APK SHA256:
  `531c913de6cdffee08eeea927182586c62a88565b7cad2533d7e67adae98bfae`.
- **Not installed or playback-verified yet.** Host recovery tests use minimal
  API stubs. Actual Android parser invocation and SABR/engine recovery must still
  be tested. Do not call this a verified fix until both pass.
- Existing `tools/martian_collect/av1_3_2160p_sb64.mp4` is truncated (no moov);
  tests intentionally use the real YouTube negative control instead. Existing
  fixture is left untouched.

## Reproduce

Required: Java/javac, apktool, smali/baksmali, ffmpeg (control fixtures), Android
SDK platform 28 and build-tools 34.0.0 at `~/.local/opt/android-sdk` (override
with `--sdk`).

```sh
gh release download 32.70 --repo yuliskov/SmartTube \
  --pattern SmartTube_beta_32.70_armeabi-v7a.apk --dir /tmp/av1guard-source
python3 tools/smarttube_av1guard/tests/run.py
python3 tools/smarttube_av1guard/build.py \
  /tmp/av1guard-source/SmartTube_beta_32.70_armeabi-v7a.apk
python3 tools/smarttube_av1guard/verify_dex.py \
  /tmp/av1guard-source/SmartTube_beta_32.70_armeabi-v7a.apk \
  tools/smarttube_av1guard/build/smarttube_32.70_av1guard.apk
```

The source APK hash is enforced because smali registers/hooks are version-specific:
`7db8a10f97a65bc5507e5c966c14af7daccc9e592e779ebc311be0d66af090f8`.
It matches the official release asset's SHA256 from GitHub's API.

Build output is `build/smarttube_32.70_av1guard.apk`. A local signing key is
generated in `build/av1guard.keystore` (password/alias `av1guard`, for test builds
only). Builds never install, launch apps or touch the TV. The binary manifest's
string pool is edited directly; all APK resources keep their original bytes.
Provider/permission names and matching package-string constants are renamed.

## Remaining verification

`tests/AndroidParserProbe.java` can invoke the **actual patched private MP4
parser** via app_process using small AV1 sample-entry fixtures, without creating
a MediaCodec, Surface, Activity or playback session. This test needs explicit
authorization to stage the APK/probe on the TV; it does not install the app.

After installation is authorized, owner starts playback in the separate app:

1. Known clean 4K SB128 stays 4K AV1, no recovery.
2. Current `dFo6XV4pWB0` rejects 4K SB64 before decoder setup and resumes using
   the highest compatible AV1 track; confirm selected itag/resolution in logs.
3. A second clean SB128 video is not stuck at the previous temporary height cap.
4. Seeking, pause/resume, manual quality changes and non-AV1 playback retain
   expected behavior. Confirm no repeated restart loop or unexpected client switch.

Read logs using `adb logcat -d -s Av1Guard`. Removing the separate app reverts the
test; the original SmartTube package and settings are not replaced. No user data
has been copied into the prototype app.

## References

- [Official SmartTube 32.70](https://github.com/yuliskov/SmartTube/releases/tag/32.70)
- [AV1 sequence/timing syntax](https://github.com/AOMediaCodec/av1-spec/blob/master/06.bitstream.syntax.md)
- Project measured matrix: `../../RESULTS.md`
  A mid-decode profile did not establish which embedded firmware copy is uploaded
  at initialization. No firmware modification is part of this prototype.
