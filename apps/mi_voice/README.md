# Far-field voice dictation for Xiaomi Mi TV ES Pro 86 (alita / M7642)

Offline Russian voice-to-text on a TV whose built-in microphone is **not** exposed to
normal Android apps. The far-field mic array is reachable only through the MediaTek/MStar
`mtktvvoc` HIDL HAL, which requires **root** (adb root works on this userdebug build; no
bootloader unlock needed).

Pipeline: **far-field mic (4 active channels) → WebRTC noise-suppression + AGC → Vosk RU → text.**

## Why two processes

A normal app (SELinux `untrusted_app`) cannot reach the vendor HAL. So capture runs in a
**root daemon**; the app talks to it over a localhost socket.

- **`daemon/`** — `mi_voc_daemon`: root TCP service on `127.0.0.1:47119`. dlopen's
  `/system/lib/libmtkvoc.so` (the vendor C client) to capture 8-ch 16 kHz PCM, averages the
  4 active mic channels, applies digital gain, runs WebRTC NS/AGC
  (`/vendor/lib/libwebrtc_audio_preprocessing.so`), and recognizes with Vosk
  (`libvosk.so` + `vosk-model-small-ru-0.22`). Protocol:
  - `"<gain> <secs> <mode>"` → `LEVEL <n>\nTEXT <t>\nPCM <bytes>\n` + raw 16 kHz mono S16LE
  - `"REC <secs>"` → same, using the **saved** gain/mode
  - `"SAVE <gain> <mode>"` → persist defaults (`/data/local/tmp/voc_settings`)
  - mode: 0 = raw (digital gain only), 1 = noise-suppress, 2 = NS + AGC
- **`apk/`** — `com.mitv.voctest` ("VOC Mic Test"):
  - **MainActivity** — tuner UI: gain slider (1..200), duration, mode, record, playback,
    and **Save** (persists gain/mode for the mic-button path).
  - **VoiceInputActivity** — handles `android.speech.action.RECOGNIZE_SPEECH` (the keyboard/app
    mic button): records via the daemon with saved settings, returns the text to the caller.
  - **VocRecognitionService** — a `RecognitionService` for the `SpeechRecognizer` API. Set it as
    the system recognizer to route voice input through this pipeline.

## Not included in this checkout (device/published binaries)

- `daemon/sysroot/` — **build-time** device libs (`/system/lib`: `libc++`, `libhidlbase`,
  `libhidltransport`, `libhwbinder`, `libutils`, `libcutils`, `liblog`, `libbase`, armv7) and
  matching AOSP android-9 headers. Pull the libs from the TV (`adb root; adb pull /system/lib`
  — root only); headers from the AOSP android-9 source snapshots (pie/android-9 era branches).
- `libvosk.so` (runtime, armv7) — build from https://github.com/alphacep/vosk-api or take from
  a vosk-android-service release.
- `vosk-model-small-ru-0.22` — download from https://alphacephei.com/vosk/models.
No binaries are shipped here; everything else builds from source.

## Build

### daemon (NDK r25c+, armv7)
Set up `daemon/sysroot/{include,lib}` as described above, make sure `ANDROID_NDK_HOME` or
`ANDROID_HOME/ndk/*` points at an NDK, then:
```
cd daemon && ./build_all.sh                   # or: ./build_one.sh mi_voc_daemon
```

### apk (plain SDK build-tools, no gradle)
Needs `ANDROID_HOME` (or `ANDROID_SDK_ROOT`), any build-tools + platform, and the newest
d8 available (old d8 crashes on newer JDKs; the script auto-picks):
```
cd apk && ./build.sh          # -> build/voctest.apk
```

## Install / run
```
adb root
adb push daemon/build/mi_voc_daemon libvosk.so /data/local/tmp/
adb push -p vosk-model-small-ru-0.22 /data/local/tmp/rumodel/
adb shell sh /data/local/tmp/voc_start.sh          # starts the daemon (dies on reboot)
adb install -r -g apk/build/voctest.apk
adb shell settings put secure voice_recognition_service com.mitv.voctest/.VocRecognitionService
```
Open "VOC Mic Test", tune gain/mode, press **Save**. The keyboard mic button then dictates
via the same pipeline. The daemon must be running (needs root; restart with `voc_start.sh`).

## Vendor preprocessing note (BeClear)

The vendor far-field DSP engine BeClear (`libvoc_preprocess.so`: beamforming + AEC + NS + AGC)
is **hardware-license-gated OFF** on this SoC: it calls `MDrv_AUTH_IPCheck` and reports
`Preprocess is Not support`, so `Voc_Preprocess_init` fails both standalone and inside the
vendor `midaemon` (the `bDoPreprocess=1` err=3). We therefore use WebRTC NS/AGC instead.
The full standalone attempt (a working glibc "second-world" loader + recovered ABI) is in
`beclear_helper/` for reference — the technique is reusable for non-auth-gated MStar libs.

## Endpointing (VAD) & responsiveness

The `REC` path uses **voice-activity detection**: it estimates the noise floor (~100 ms),
waits for speech (3 consecutive frames above `noiseFloor*4+300`, avg-abs), then stops ~700 ms
after speech ends (or at `maxSecs`, or after ~4 s of no speech). So the mic button returns
shortly after you stop talking instead of always recording a fixed window. Thresholds live in
`doRecognize()`; the daemon logs `[vad noiseFloor=.. framesUsed=.. end=..]` per request to tune.

The delay you feel is the capture window (now speech-bounded) plus a short Vosk pass, not slow
recognition. There is no live "listening" level animation on the RecognitionService path because
capture is blocking (no streaming RMS); the RECOGNIZE_SPEECH activity shows a "Слушаю…" screen.

## Autostart

`daemon/boot-autostart.sh` — append to the device root boot script (`/sdcard/adbroot/boot.sh`
on this TV) so the daemon comes up on every boot.

## Gotcha: OPENPARAMS alignment

`MI_VOC_Open` reads its 16-byte OPENPARAMS with an 8-byte-aligned load — the params buffer
MUST be 8-byte aligned (`alignas(8)`) or it SIGBUSes depending on stack layout.
