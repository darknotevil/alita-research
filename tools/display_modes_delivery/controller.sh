#!/system/bin/sh
# Prepared offline. No action by default; no boot hook is installed.
set -eu

D=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
case "$D" in /data/local/adbroot/display_modes/*) ;; *) echo 'Unrecognized staging directory' >&2; exit 2;; esac
test "$(id -u)" = 0
test "$(stat -c '%u:%a' "$D")" = 0:700
test ! -L "$D/expected.conf"
test "$(stat -c '%u:%a' "$D/expected.conf")" = 0:600
# Parse data, never source a device-side shell fragment.
awk -F= 'NF!=2 || ($1!="ORIGINAL_SHA" && $1!="PATCHED_SHA" && $1!="SF_ORIGINAL_SHA" && $1!="SF_PATCHED_SHA") {bad=1} END {exit bad || (NR!=2 && NR!=4)}' "$D/expected.conf"
ORIGINAL_SHA=$(awk -F= '$1=="ORIGINAL_SHA" {print $2}' "$D/expected.conf")
PATCHED_SHA=$(awk -F= '$1=="PATCHED_SHA" {print $2}' "$D/expected.conf")
test "${#ORIGINAL_SHA}" = 64 && test "${#PATCHED_SHA}" = 64
case "$ORIGINAL_SHA$PATCHED_SHA" in *[!0-9a-f]*) exit 2;; esac
SF_ORIGINAL_SHA=$(awk -F= '$1=="SF_ORIGINAL_SHA" {print $2}' "$D/expected.conf")
SF_PATCHED_SHA=$(awk -F= '$1=="SF_PATCHED_SHA" {print $2}' "$D/expected.conf")
SF_ENABLED=0
if test -n "$SF_ORIGINAL_SHA$SF_PATCHED_SHA"; then
    test "${#SF_ORIGINAL_SHA}" = 64 && test "${#SF_PATCHED_SHA}" = 64
    case "$SF_ORIGINAL_SHA$SF_PATCHED_SHA" in *[!0-9a-f]*) exit 2;; esac
    SF_ENABLED=1
fi
TARGET=/vendor/lib/hw/hwcomposer.m7642.so
SF_TARGET=/system/lib/libsurfaceflinger.so
SERVICE=vendor.hwcomposer-2-3
COMPOSER=mstar.hardware.hwcomposer.composer@2.3-service
LABEL=u:object_r:same_process_hal_file:s0

sha() { sha256sum "$1" | awk '{print $1}'; }
boot() { cat /proc/sys/kernel/random/boot_id; }
journal() { printf 'pid=%s boot=%s uptime=%s phase=%s\n' "$$" "$(boot)" "$(cut -d' ' -f1 /proc/uptime)" "$*" >> "$D/activation.journal"; }
mounted() {
    wanted_mount=${1:-$TARGET}
    while IFS=' ' read -r _id _parent _device _root mountpoint _rest; do
        if test "$mountpoint" = "$wanted_mount"; then return 0; fi
    done < /proc/self/mountinfo
    return 1
}
one_pid() { p=$(pidof "$COMPOSER"); case "$p" in ''|*[!0-9]*) return 1;; esac; printf '%s\n' "$p"; }
one_sf_pid() { p=$(pidof surfaceflinger); case "$p" in ''|*[!0-9]*) return 1;; esac; printf '%s\n' "$p"; }
rx_record_matches() {
    wanted_device=$1
    wanted_inode=$2
    # String matching only. The device awk mishandles `END {exit !found}`
    # on the last [vectors] record, so this proof must not use that AST path.
    while IFS=' ' read -r _range perms _offset mapdevice mapinode _rest; do
        case "$perms" in
        *x*) if test "$mapdevice" = "$wanted_device" && test "$mapinode" = "$wanted_inode"; then return 0; fi;;
        esac
    done
    return 1
}
file_rx_mapped() {
    # Match backing device+inode and an executable mapping; bind paths in maps
    # need not spell the /vendor target. Linux glibc dev_t encoding, small block
    # device values on alita; no guessed RIU/kernel addresses.
    p=$1
    backing=$2
    dev=$(stat -c '%d' "$backing")
    major=$(((dev >> 8) & 4095))
    minor=$(((dev & 255) | ((dev >> 12) & 1048320)))
    mapdev=$(printf '%02x:%02x' "$major" "$minor")
    inode=$(stat -c '%i' "$backing")
    test -r "/proc/$p/maps" || return 1
    rx_record_matches "$mapdev" "$inode" < "/proc/$p/maps"
}
patched_rx_mapped() { file_rx_mapped "$1" "$D/hwcomposer.m7642.so"; }
sf_rx_mapped() { file_rx_mapped "$1" "$D/libsurfaceflinger.so"; }
namespace_check() {
    pid=$(one_pid)
    ns=$(readlink /proc/self/ns/mnt)
    test "$ns" = "$(readlink /proc/1/ns/mnt)"
    test "$ns" = "$(readlink "/proc/$pid/ns/mnt")"
    if test "$SF_ENABLED" = 1; then
        sfpid=$(one_sf_pid)
        test "$ns" = "$(readlink "/proc/$sfpid/ns/mnt")"
    fi
}
stage_files_check() {
    test "$(getprop ro.build.version.incremental)" = 7403
    test "$(sha "$D/original.so")" = "$ORIGINAL_SHA"
    test "$(sha "$D/hwcomposer.m7642.so")" = "$PATCHED_SHA"
    test "$(stat -c '%u' "$D")" = 0
    test "$(stat -c '%u' "$D/hwcomposer.m7642.so")" = 0
    # Known fixed alphanumeric basename; Android ls -Z supplies SELinux context.
    # shellcheck disable=SC2012
    test "$(ls -Z "$D/hwcomposer.m7642.so" | awk '{print $1}')" = "$LABEL"
    if test "$SF_ENABLED" = 1; then
        test "$(sha "$D/sf-original.so")" = "$SF_ORIGINAL_SHA"
        test "$(sha "$D/libsurfaceflinger.so")" = "$SF_PATCHED_SHA"
        test "$(stat -c '%u' "$D/libsurfaceflinger.so")" = 0
        # shellcheck disable=SC2012
        test "$(ls -Z "$D/libsurfaceflinger.so" | awk '{print $1}')" = u:object_r:system_file:s0
    fi
}
stage_check() { stage_files_check; namespace_check; }
activation_check() {
    stage_check
    test "$(boot)" = "$1"
    case "$(getenforce)" in Enforcing|Permissive) ;; *) echo 'Unknown SELinux state; no toggle attempted' >&2; exit 2;; esac
    test -z "$(getprop vendor.mstar.override.refresh.rate)"
    HWC_PREEXISTING=0
    current_hwc=$(sha "$TARGET")
    if test "$current_hwc" = "$PATCHED_SHA" && test "$SF_ENABLED" = 1; then
        mounted
        test "$(cat "$D/active.receipt")" = "$1 $PATCHED_SHA"
        patched_rx_mapped "$(one_pid)"
        HWC_PREEXISTING=1
    else
        test "$current_hwc" = "$ORIGINAL_SHA"
        if mounted; then echo 'Target already has a file bind mount' >&2; exit 2; fi
        test ! -e "$D/active.receipt"
    fi
    if test "$SF_ENABLED" = 1; then
        test "$(sha "$SF_TARGET")" = "$SF_ORIGINAL_SHA"
        if mounted "$SF_TARGET"; then echo 'SF target already bound' >&2; exit 2; fi
        test ! -e "$D/sf.active.receipt"
    fi
}

action=${1:-plan}
case "$action" in
plan)
    echo 'Staged only: no mount, restart or boot integration.'
    echo 'Activation requires new explicit owner permission for BOTH HAL and SF restart.'
    ;;
status)
    stage_check
    printf 'BOOT=%s\nTARGET_SHA=%s\nOVERRIDE=%s\nPID=%s\n' "$(boot)" "$(sha "$TARGET")" "$(getprop vendor.mstar.override.refresh.rate)" "$(one_pid)"
    if mounted; then echo TARGET_FILE_MOUNTED=1; else echo TARGET_FILE_MOUNTED=0; fi
    if test "$SF_ENABLED" = 1; then
        printf 'SF_TARGET_SHA=%s\nSF_STAGED_SHA=%s\n' "$(sha "$SF_TARGET")" "$SF_PATCHED_SHA"
        if mounted "$SF_TARGET"; then echo SF_FILE_MOUNTED=1; else echo SF_FILE_MOUNTED=0; fi
    fi
    ;;
verify-mapping)
    stage_files_check
    pid=$(one_pid)
    if patched_rx_mapped "$pid"; then echo PATCHED_RX_MAPPED=1; else echo PATCHED_RX_MAPPED=0; fi
    ;;
arm-exception)
    test "${3:-}" = --owner-authorized-hal-and-sf-restart
    activation_check "${2:?expected boot required}"
    test ! -e "$D/activate.once"
    umask 077
    token="$2 $PATCHED_SHA"
    if test "$SF_ENABLED" = 1; then token="$token $SF_PATCHED_SHA"; fi
    printf '%s\n' "$token" > "$D/activate.once"
    echo 'One-shot marker created for this boot only; no service action yet.'
    ;;
activate-exception)
    test "${3:-}" = --owner-authorized-hal-and-sf-restart
    expected_boot=${2:?expected boot required}
    journal 'ACTIVATION_BEGIN'
    activation_check "$expected_boot"
    token="$expected_boot $PATCHED_SHA"
    if test "$SF_ENABLED" = 1; then token="$token $SF_PATCHED_SHA"; fi
    test "$(cat "$D/activate.once")" = "$token"
    # Consume BEFORE any bind/restart. Nothing invokes this script at boot.
    rm "$D/activate.once"
    journal 'ONESHOT_CONSUMED'
    mkdir "$D/activation.lock"
    old_pid=$(one_pid)
    old_sf_pid=$(one_sf_pid)
    did_mount=0
    did_sf_mount=0
    cleanup() {
        code=$?
        trap - EXIT
        set +e
        journal "CONTROLLER_EXIT status=$code mounted=$did_mount"
        if test "$code" != 0 && test "$did_sf_mount" = 1; then
            journal "FAILURE_SF_BEFORE_UNMOUNT sha=$(sha "$SF_TARGET")"
            umount "$SF_TARGET"
            journal "FAILURE_SF_AFTER_UNMOUNT unmount_status=$? sha=$(sha "$SF_TARGET")"
            printf '%s %s\n' "$expected_boot" "$SF_PATCHED_SHA" > "$D/sf.activation.failed"
        fi
        if test "$code" != 0 && test "$did_mount" = 1; then
            journal "FAILURE_TARGET_BEFORE_UNMOUNT sha=$(sha "$TARGET") ns=$(readlink /proc/self/ns/mnt)"
            umount "$TARGET"
            unmount_code=$?
            journal "FAILURE_TARGET_AFTER_UNMOUNT unmount_status=$unmount_code sha=$(sha "$TARGET")"
            printf '%s %s\n' "$expected_boot" "$PATCHED_SHA" > "$D/activation.failed"
        fi
        rmdir "$D/activation.lock" || true
        exit "$code"
    }
    trap cleanup EXIT
    if test "$HWC_PREEXISTING" = 0; then
        journal 'BIND_BEGIN'
        mount -o bind "$D/hwcomposer.m7642.so" "$TARGET"
        did_mount=1
        test "$(sha "$TARGET")" = "$PATCHED_SHA"
        printf '%s %s\n' "$expected_boot" "$PATCHED_SHA" > "$D/active.receipt"
        journal "BIND_VISIBLE sha=$PATCHED_SHA"
    else
        journal "PRESERVE_EXISTING_HWC_BIND sha=$PATCHED_SHA"
    fi
    if test "$SF_ENABLED" = 1; then
        journal 'SF_BIND_BEGIN'
        mount -o bind "$D/libsurfaceflinger.so" "$SF_TARGET"
        did_sf_mount=1
        test "$(sha "$SF_TARGET")" = "$SF_PATCHED_SHA"
        printf '%s %s\n' "$expected_boot" "$SF_PATCHED_SHA" > "$D/sf.active.receipt"
        journal "SF_BIND_VISIBLE sha=$SF_PATCHED_SHA"
    fi
    # Exact original service rc contains: onrestart restart surfaceflinger.
    journal "BEFORE_RESTART old_pid=$old_pid"
    setprop ctl.restart "$SERVICE"
    journal 'RESTART_REQUEST_RETURNED'
    i=0
    new_pid=$old_pid
    matched=0
    while test "$i" -lt 30; do
        sleep 1
        new_pid=$(one_pid 2>/dev/null || true)
        new_sf_pid=$(one_sf_pid 2>/dev/null || true)
        journal "WAIT_NEW_MAPPING tick=$i pid=$new_pid sfpid=$new_sf_pid"
        if test -n "$new_pid" && test "$new_pid" != "$old_pid" && patched_rx_mapped "$new_pid"; then
            if test "$SF_ENABLED" = 0 || { test -n "$new_sf_pid" && test "$new_sf_pid" != "$old_sf_pid" && sf_rx_mapped "$new_sf_pid"; }; then matched=1; break; fi
        fi
        i=$((i+1))
    done
    test "$matched" = 1
    test "$(boot)" = "$expected_boot"
    patched_rx_mapped "$new_pid"
    journal "PATCHED_RX_LOADED pid=$new_pid target_sha=$(sha "$TARGET")"
    if test "$SF_ENABLED" = 1; then journal "SF_PATCHED_RX_LOADED pid=$new_sf_pid target_sha=$(sha "$SF_TARGET")"; fi
    printf 'LOADED_PID=%s\nBIND_ACTIVE=1\n' "$new_pid"
    echo 'Loaded artifact verified; system supported/default/active mode publication still requires acceptance checks.'
    ;;
revert|revert-sf)
    # Recovery must still work when the HAL is absent or crash-looping.
    stage_files_check
    test "$(readlink /proc/self/ns/mnt)" = "$(readlink /proc/1/ns/mnt)"
    test "${2:?expected boot required}" = "$(boot)"
    current_sha=$(sha "$TARGET")
    needs_reboot=0
    if test "$SF_ENABLED" = 1; then
        for receipt in "$D/sf.active.receipt" "$D/sf.activation.failed" "$D/sf.revert.receipt"; do
            if test -f "$receipt" && test "$(cat "$receipt")" = "$2 $SF_PATCHED_SHA"; then needs_reboot=1; fi
        done
        for p in $(pidof surfaceflinger 2>/dev/null || true); do
            if sf_rx_mapped "$p"; then needs_reboot=1; fi
        done
        if mounted "$SF_TARGET"; then
            test "$(sha "$SF_TARGET")" = "$SF_PATCHED_SHA"
            test "$(cat "$D/sf.active.receipt")" = "$2 $SF_PATCHED_SHA"
            umount "$SF_TARGET"
            needs_reboot=1
        fi
        test "$(sha "$SF_TARGET")" = "$SF_ORIGINAL_SHA"
        if test "$needs_reboot" = 1; then printf '%s %s\n' "$2" "$SF_PATCHED_SHA" > "$D/sf.revert.receipt"; fi
        rm -f "$D/sf.active.receipt" "$D/sf.activation.failed"
    fi
    if test "$action" = revert-sf; then
        printf 'SF_TARGET_RESTORED=1\nHWC_BIND_PRESERVED=1\nNORMAL_RELOAD_REQUIRED_IF_PATCH_WAS_LOADED=%s\n' "$needs_reboot"
        exit 0
    fi
    for receipt in "$D/active.receipt" "$D/activation.failed" "$D/revert.receipt"; do
        if test -f "$receipt" && test "$(cat "$receipt")" = "$2 $PATCHED_SHA"; then needs_reboot=1; fi
    done
    for p in $(pidof "$COMPOSER" 2>/dev/null || true); do
        if patched_rx_mapped "$p"; then needs_reboot=1; fi
    done
    if mounted; then
        test "$current_sha" = "$PATCHED_SHA"
        test "$(cat "$D/active.receipt")" = "$2 $PATCHED_SHA"
        umount "$TARGET"
        needs_reboot=1
    else
        test "$current_sha" = "$ORIGINAL_SHA"
    fi
    test "$(sha "$TARGET")" = "$ORIGINAL_SHA"
    if test "$needs_reboot" = 1; then printf '%s %s\n' "$2" "$PATCHED_SHA" > "$D/revert.receipt"; fi
    rm -f "$D/activate.once" "$D/active.receipt" "$D/activation.failed"
    printf 'TARGET_RESTORED=1\nNORMAL_REBOOT_REQUIRED_IF_PATCH_WAS_LOADED=%s\n' "$needs_reboot"
    echo 'No reboot or service restart was performed by revert.'
    ;;
*) echo 'Usage: controller.sh plan|status|verify-mapping|arm-exception BOOT FLAG|activate-exception BOOT FLAG|revert BOOT' >&2; exit 2;;
esac
