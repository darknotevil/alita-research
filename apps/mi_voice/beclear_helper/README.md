# BeClear standalone helper — ATTEMPT, BLOCKED BY HW IP AUTH

Goal (lever #5): run the vendor far-field preprocessing engine `libvoc_preprocess.so`
(BeClear: 4-mic beamforming + NS + AGC) in our own root process, bypassing `midaemon`.

## What works (proven)
- Cross-build a glibc ARM hard-float binary for the MStar "second world" with a custom
  `start.S` crt, linked against the DEVICE glibc 2.21 (`re/devglibc/`), interp
  `/mnt/vendor/tvservice/glibc/ld-linux.so.3`. Runs on the TV. Needs only GLIBC_2.4.
- Load the whole second world (`probe2.c` / `load_world()`): dlopen every lib in
  `/mnt/vendor/tvservice/glibc/` except HW drivers `libdrv*` (keep libdrvIPAUTH),
  multi-pass. 157/161 load; `libvoc_preprocess.so` resolves; all 4 `Voc_Preprocess_*`
  symbols reachable. midaemon untouched, TV stable.
- Full ABI recovered in `beclear.h` (from libmi_server.so DWARF): VocPreprocessConfig,
  init/set_param/routine/destroy, buffer formats (6ch in = 4 mic + 2 ref int16
  interleaved, block_size samples; 1ch UFB mono out).

## The blocker (definitive)
`beclear_probe.c` calls `Voc_Preprocess_init(&cfg)` for real. It prints
`IsSupportPreprocess: no` / `Preprocess is Not support.` and returns NULL.
The gate is INSIDE `libvoc_preprocess.so`, which calls **`MDrv_AUTH_IPCheck`**
(hardware IP-block license/authentication via libdrvIPAUTH, chip fuses/secure keys).
On this SoC (alita/M7642 SKU) preprocess is NOT authenticated → init always fails.
This is the SAME reason midaemon's `bDoPreprocess=1` returns err=3. Not a config flag;
can't be flipped without defeating secure-boot-level IP auth. That is why XiaoAI used
its own software beamformer (libmdspeech.so), never BeClear.

## Build
Needs the MStar "second world" material, which is NOT included in this checkout: the device
glibc 2.21 tree (`devglibc/`, pulled from the TV's `/mnt/vendor/tvservice/glibc/`) and the
recovered headers that lived in `re/`. From a firmware dump or the TV itself, arrange:
`../re/devglibc/lib{c,dl}-2.21.so` etc. Then:
    arm-linux-gnueabihf-gcc -O2 -I../re -nostdlib -nostartfiles \
      -Wl,--dynamic-linker=/mnt/vendor/tvservice/glibc/ld-linux.so.3 \
      -Wl,-rpath-link,../re/devglibc start.S beclear_probe.c \
      ../re/devglibc/libc.so.6 ../re/devglibc/libdl.so.2 ../re/devglibc/ld-2.21.so \
      $(arm-linux-gnueabihf-gcc -print-libgcc-file-name) -o beclear_probe
    # run: LD_LIBRARY_PATH=/mnt/vendor/tvservice/glibc ./beclear_probe

## Verdict
BeClear is hardware-gated off on this TV. Use WebRTC NS+AGC (libwebrtc_audio_preprocessing.so,
already shipped in mi_voc_daemon) instead.
