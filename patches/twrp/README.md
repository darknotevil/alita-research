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

Use the [pinned Omni/TWRP Android 9 manifest](twrp9.xml), a compatible Android 9 Linux build host and your own stock 6589 recovery image. The original host supplied Python 2 for legacy ARM GCC wrappers. Set ALITA to the absolute path of this repository, TWRP to the root of a clean source checkout synced to the manifest, STOCK to the stock recovery image and UNPACK to AOSP unpack_bootimg.py from platform/system/tools/mkbootimg at revision 2fe7d1583e874b45eb678d10e1450a6e70ff4cb4.

Run in Bash. The device patch selects the landscape theme, disables screen blanking, reduces recovery init to USB, IR and device-label setup, and limits the fstab to USB, system, cache and vendor. MTP is disabled. Data decryption is untested.

```bash
set -e
git -C "$ALITA" submodule update --init source/xiaomi_alita_twrp
device="$TWRP/device/xiaomi/alita"
git clone "$ALITA/source/xiaomi_alita_twrp" "$device"
git -C "$device" checkout --detach c361cb62f93b9afca1009e96a6ad5fe1a33631f1
git -C "$device" apply "$ALITA/patches/twrp/device-6589.patch"
stock_parts=$(mktemp -d)
python3 "$UNPACK" --boot_img "$STOCK" --out "$stock_parts"
(cd "$stock_parts" && echo 'eb7e3aa4f9fb4a203b0d4261b9cf3bb394bedd8b3e88739654b9e18a9d02a02b  kernel' | sha256sum -c -)
cmp "$stock_parts/recovery_dtbo" "$device/prebuilt/dtbo.img"
cp "$stock_parts/kernel" "$device/prebuilt/kernel"
git -C "$TWRP/build/make" apply "$ALITA/patches/twrp/twrp-platform.patch"
cd "$TWRP"
export ALLOW_MISSING_DEPENDENCIES=true
source build/envsetup.sh
lunch omni_alita-eng
m recoveryimage
```

The stock 6589 kernel differs from the 6129 prebuilt. The 704-byte recovery DTBO matches byte for byte. The platform patch keeps the stock command line's single buildvariant and restores Android 9 version metadata.

## Offline verification

The recorded image occupies **31,588,352 bytes** of the 33,554,432-byte recovery partition. Its SHA-256 is `d1d040b27798f808d4ab9becbccf2e2b50bc79bbe78f04b7ba4db0884ce5ee97`. This identifies the measured build. Compare a rebuild by unpacking its kernel and recovery DTBO against stock, checking boot header v1, 2048-byte pages, load addresses and command line, and checking the ramdisk for the ARM ELF32 recovery executable, patched fstab and m7642 init file. The image lacks a Xiaomi signature and stock AVB footer. [Recorded header fields and component hashes](twrp-6589.txt).
