# TWRP for Xiaomi Mi TV ES Pro 86 (alita)

TWRP 3.7.0_9 was built offline for firmware **6589**. The resulting recovery image was unpacked and compared with the stock recovery. Boot, display output, theme scaling, remote input and restore remain untested on the TV. Firmware **7403** needs a separate comparison against its own recovery.

## Earlier TV recovery projects

| Device | Author and source | Evidence |
|---|---|---|
| Xiaomi MiTV-MFTP0, alita 6129 | [Nirvana-EVO](https://github.com/Nirvana-EVO/android_device_xiaomi_alita/tree/c361cb62f93b9afca1009e96a6ad5fe1a33631f1) | Generated Omni/TWRP device tree with kernel and DTBO. This is the base of the 6589 adaptation. The tree alone does not establish a successful boot. |
| TCL M7642 | [shenzong168](https://github.com/shenzong168/android_device_tcl_tcl_m7642/tree/30a70a5b446359e56f060c97ae84304c95a232d1) | Generated device tree for a TCL TV on the same platform. |
| Harper 43F750TS, MT5867 | [ManInTheMirrow](https://github.com/ManInTheMirrow/twrp-mstar_device_harper_43F750TS/tree/c765ec68bd49d9b02342f6bbe9d321f9450b4a05) | The author shows recovery rendering on the Harper panel and reports a yellow tint. |
| M7332 / MT9632 | [salimalqaaod1-lgtm](https://github.com/salimalqaaod1-lgtm/twrp_device_m7332/tree/f269e970e9e2fecacee367ef9d93a25652cc0d97) | Generated device tree for another TV platform. Runtime status is unconfirmed. |

## Building the 6589 adaptation

The firmware input can be fetched directly from Xiaomi. We extracted `boot.img` from the official **6589 user** full OTA and compared its kernel and recovery DTBO byte for byte with the saved stock recovery. Both matched. The kernel in **6589 userdebug** differs. The build downloads just the ZIP entry and checks its SHA-256. No partition dump or TV connection is required. [Xiaomi 6589 user full OTA](https://ota-mitv.cdn.pandora.xiaomi.com/translator/full/package-alita-6589-user.zip)

Use Bash on x86-64 Ubuntu with a case-sensitive filesystem. Allow about 35 GiB of free space for a shallow checkout and build. The checkout includes its own JDK. Install the standard host utilities first:

```bash
sudo apt-get install build-essential git curl ca-certificates python3 unzip zip rsync bc cpio file binutils dpkg-dev zlib1g-dev libc6-i386
```

From an empty working directory, fetch the [226-project manifest](twrp9.xml), host tools and unpacker. Keep this Bash session for the remaining commands.

```bash
set -eo pipefail
WORK=$PWD
STOCK="$WORK/stock-6589-boot.img"
ALITA="$WORK/alita-research"
TWRP="$WORK/twrp"
HOST="$WORK/host-tools"
git clone https://github.com/darknotevil/alita-research.git "$ALITA"
git -C "$ALITA" submodule update --init source/xiaomi_alita_twrp
python3 "$ALITA/tools/ota_updater/pull_entry.py" --incr 6589 --type user --entry boot.img --out "$STOCK"
(cd "$WORK" && echo '049e4d449f028d76a3a48e70f99d1a7ccfca7cf00c62642aef0d8e2f7727d733  stock-6589-boot.img' | sha256sum -c -)
bash "$ALITA/patches/twrp/host-tools.sh" "$HOST"
mkdir -p "$WORK/bin" "$TWRP"
curl -fsSL https://storage.googleapis.com/git-repo-downloads/repo -o "$WORK/bin/repo"
chmod +x "$WORK/bin/repo"
export PATH="$WORK/bin:$PATH"
cd "$TWRP"
repo init -u "$ALITA" -b "$(git -C "$ALITA" rev-parse HEAD)" -m patches/twrp/twrp9.xml --depth=1 --no-clone-bundle
repo sync -c -j4 --no-tags --no-clone-bundle
git clone --depth=1 --branch android-13.0.0_r75 https://android.googlesource.com/platform/system/tools/mkbootimg "$WORK/mkbootimg"
test "$(git -C "$WORK/mkbootimg" rev-parse HEAD)" = 2fe7d1583e874b45eb678d10e1450a6e70ff4cb4
UNPACK="$WORK/mkbootimg/unpack_bootimg.py"
```

Apply the patches once in the fresh checkout. The device patch selects the landscape theme, disables screen blanking, reduces recovery init to USB, IR and device-label setup, and limits the fstab to USB, system, cache and vendor. MTP is disabled.

```bash
device="$TWRP/device/xiaomi/alita"
git clone "$ALITA/source/xiaomi_alita_twrp" "$device"
git -C "$device" checkout --detach c361cb62f93b9afca1009e96a6ad5fe1a33631f1
git -C "$device" apply "$ALITA/patches/twrp/device-6589.patch"
stock_parts="$WORK/stock-parts"
python3 "$UNPACK" --boot_img "$STOCK" --out "$stock_parts" > "$WORK/stock-header.txt"
(cd "$stock_parts" && echo 'eb7e3aa4f9fb4a203b0d4261b9cf3bb394bedd8b3e88739654b9e18a9d02a02b  kernel' | sha256sum -c -)
cmp "$stock_parts/recovery_dtbo" "$device/prebuilt/dtbo.img"
cp "$stock_parts/kernel" "$device/prebuilt/kernel"
git -C "$TWRP/build/make" apply "$ALITA/patches/twrp/twrp-platform.patch"
gcc_dir="$TWRP/prebuilts/gcc/linux-x86/arm/arm-linux-androideabi-4.9"
for wrapper in bin/arm-linux-androideabi-gcc bin/arm-linux-androideabi-g++ arm-linux-androideabi/bin/as; do
    sed -i '1s|^#! */usr/bin/python$|#!/usr/bin/env python2|' "$gcc_dir/$wrapper"
done
```

Build with the local Python 2, parser tools and legacy shared libraries. On Ubuntu 26.04 install `gnu-coreutils` and select GNU sort and comm as shown below. The default uutils pair failed the Android linker symbol-list comparison on the rebuild. Ubuntu 24.04 already supplies the GNU versions.

```bash
if test -x /usr/bin/gnucomm && test -x /usr/bin/gnusort; then
    ln -sf /usr/bin/gnucomm "$WORK/bin/comm"
    ln -sf /usr/bin/gnusort "$WORK/bin/sort"
fi
export PATH="$HOST/usr/bin:$WORK/bin:$PATH"
export LD_LIBRARY_PATH="$HOST/lib/x86_64-linux-gnu:$HOST/usr/lib/x86_64-linux-gnu"
export BISON_PKGDATADIR="$HOST/usr/share/bison" M4="$HOST/usr/bin/m4"
export ALLOW_MISSING_DEPENDENCIES=true LC_ALL=C BUILD_USERNAME=builder BUILD_HOSTNAME=localhost
cd "$TWRP"
source build/envsetup.sh
lunch omni_alita-eng
build/soong/soong_ui.bash --make-mode -j4 recoveryimage
```

The stock 6589 kernel differs from the 6129 prebuilt. The 704-byte recovery DTBO matches byte for byte. The platform patch keeps the stock command line's single buildvariant and restores Android 9 version metadata.

## Offline verification

The recorded image occupies **31,588,352 bytes** of the 33,554,432-byte recovery partition. Its SHA-256 is `d1d040b27798f808d4ab9becbccf2e2b50bc79bbe78f04b7ba4db0884ce5ee97`. This identifies the measured build. Compare a rebuild by unpacking its kernel and recovery DTBO against stock, checking boot header v1, 2048-byte pages, load addresses and command line, and checking the ramdisk for the ARM ELF32 recovery executable, patched fstab and m7642 init file. The image lacks a Xiaomi signature and stock AVB footer. [Recorded header fields and component hashes](twrp-6589.txt).

A clean Ubuntu 26.04 build downloaded all 226 projects, unpacked the host tools and used only the public 6589 user OTA for firmware input. It produced **31,588,352 bytes**, SHA-256 `e68d8010ddf0940b85a8e55422eea8f638a18c256a3a2665c07d966b1241ba16`. Its kernel, DTBO and selected header fields matched stock. The ramdisk contained the patched fstab, m7642 init file and ARM ELF32 recovery. The whole-image hash can change between builds. To check your output in the same shell:

```bash
img="$TWRP/out/target/product/alita/recovery.img"
test "$(stat -c %s "$img")" -le 33554432
parts="$WORK/rebuilt-parts"
python3 "$UNPACK" --boot_img "$img" --out "$parts" > "$WORK/rebuilt-header.txt"
cmp "$stock_parts/kernel" "$parts/kernel"
cmp "$stock_parts/recovery_dtbo" "$parts/recovery_dtbo"
fields='load address|page size|header version|command line args|boot header size'
diff -u <(grep -E "$fields" "$WORK/stock-header.txt") <(grep -E "$fields" "$WORK/rebuilt-header.txt")
gzip -dc "$parts/ramdisk" | cpio -i --quiet --to-stdout etc/recovery.fstab | cmp - "$device/recovery.fstab"
gzip -dc "$parts/ramdisk" | cpio -i --quiet --to-stdout init.recovery.m7642.rc | cmp - "$device/recovery/root/init.recovery.m7642.rc"
gzip -dc "$parts/ramdisk" | cpio -i --quiet --to-stdout sbin/recovery > "$parts/recovery"
file "$parts/recovery"
sha256sum "$img"
```
