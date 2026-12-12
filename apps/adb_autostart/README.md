# adb_autostart — on-device root autostart (no unlock, no host)

Persistent, editable **root at every boot** on the Mi TV ES Pro 86 (MediaTek/MStar,
Android 9, locked bootloader, verity enforcing), with no PC and no bootloader unlock.

## How it works
`Projectivy Launcher` (default HOME, started by init every boot) launches our app via its
"autostart app" feature (pref `power_autostart_source=com.probe.adbroot`) → the launch
clears the app's "stopped" flag → `MainActivity.onCreate` opens TCP 127.0.0.1:5555 to the
on-device adbd → runs the payload via **su 0** → root in the `u:r:su:s0` domain
(mount-capable) → executes the editable `/sdcard/adbroot/boot.sh`.

`MainActivity` shows **no UI**: it is a translucent, `excludeFromRecents` activity that
fires the payload on a background thread and immediately calls `finish()`, so the screen
returns to the launcher at once. The background thread outlives the activity (the process
stays alive as a cached process) and keeps reading `boot.sh` output until it writes
`probe.log` — no race with the adb-socket teardown. NB: a detached kill from inside
`boot.sh` (`setsid`/`nohup`/`&`) does NOT work — adbd SIGKILLs the whole shell session on
EOF — which is why the dismissal lives in the app, not the payload.

Why each piece is needed:
- adbd on a userdebug build listens on :5555 and accepts unauthenticated local
  connections (`ro.adb.secure` empty). It boots as **shell**, so the payload uses `su 0`
  to escalate (userdebug su is `-rwsr-x--- root shell`; shell→su_exec auto-transitions).
- The manifest deliberately has **no BOOT_COMPLETED receiver** and no
  `RECEIVE_BOOT_COMPLETED` permission: on this firmware a sideloaded app is force-stopped
  at boot, so a plain receiver is unreliable. Projectivy's built-in "autostart app" is
  the working trigger and clears the helper's stopped flag.
- **Projectivy autostart at boot does NOT require its AccessibilityService.** Verified
  with accessibility fully off (`enabled_accessibility_services` empty): Projectivy still
  launched the app at boot and the root payload ran. Keep accessibility OFF — Projectivy's
  own a11y service filters key events and breaks volume-key hold-repeat.

## Accessibility must stay OFF (volume-hold bug)
Projectivy's AccessibilityService declares `canRequestFilterKeyEvents` and **swallows the
auto-repeat of held volume keys** (single VOL± taps work, holding to ramp does not). Since
boot autostart needs no a11y anyway, leave `enabled_accessibility_services` empty.
`BootA11yService` is included in the APK as an inert fallback (capabilities=0, no key
filtering) but does NOT work as a trigger on this device — the system purges the
enabled-a11y entry of a stopped sideload app, so it never binds. Do not rely on it; the
working trigger is Projectivy autostart.

## Files
- `src/com/probe/adbroot/` — helper app (pure-Java ~80-line adb-protocol client;
  no dadb/kotlin/gradle).
  - `MainActivity.java` — the real trigger: invisible (translucent, no UI), fires the
    payload on launch (incl. Projectivy autostart) then `finish()`es immediately.
  - `AdbClient.java` — minimal adb protocol client (CNXN/OPEN/OKAY/WRTE/CLSE, no-auth path).
  - `Probe.java` — payload command (`su 0 sh -c ...` runs `/sdcard/adbroot/boot.sh`),
    appends output to `files/probe.log`.
  - `BootA11yService.java` — inert fallback a11y trigger (does not bind on this device).
- `res/xml/adbprobe_a11y.xml` — a11y config; deliberately NO `canRequestFilterKeyEvents`.
- `AndroidManifest.xml` — v4 manifest (versionCode 4), no boot receiver.
- `build.sh` — rebuilds `adbprobe.apk` from source; generates a fresh local
  `debug.keystore` on first run (never shipped).
- `boot.sh.example` — safe minimal starting point for the payload; copy to the TV as
  `/sdcard/adbroot/boot.sh` (== `/data/media/0/adbroot/boot.sh`). Edit with any file
  manager / `adb push` (no root needed) or as root. Must be idempotent.

## Build (clean checkout, offline)
Needs JDK (`javac`), Android SDK build-tools 34.0.0 and `platforms;android-28`:
```sh
ANDROID_SDK_ROOT=/path/to/sdk ./build.sh    # or set BT / AJ explicitly
```
Produces `adbprobe.apk` (debug-signed). The signing keystore is generated locally on
first build and is not distributed.

## One-time setup on the TV
```sh
adb install -r adbprobe.apk
adb shell 'mkdir -p /sdcard/adbroot'
adb push boot.sh.example /sdcard/adbroot/boot.sh   # then edit it on the TV
# in Projectivy UI: Settings → Power → Autostart → pick "AdbProbe"
#   (or set pref power_autostart_source=com.probe.adbroot). Accessibility: leave OFF.
adb shell am start -n com.probe.adbroot/.MainActivity   # launch once to un-stop
```
Verify after a reboot:
`adb shell 'su 0 cat /data/user/0/com.probe.adbroot/files/probe.log'`
→ fresh `trigger=AUTOSTART runner_uid=0 ctx=u:r:su:s0` + boot.sh output. (A manual
`am start` logs the same, also labelled AUTOSTART.)

## Notes / caveats
- `/sdcard/...` is writable by any app holding storage permission → a rogue app could
  inject root commands into boot.sh. Safer alternatives (change the path in `Probe.CMD`):
  `/data/local/tmp/adbroot/boot.sh` (adb-only) or `/data/adbroot/boot.sh` (root-only).
- Does not bypass verity or unlock anything — it only re-applies runtime state
  (governor, props, mounts, tweaks) as root at each boot.
