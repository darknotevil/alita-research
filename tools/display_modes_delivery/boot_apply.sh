#!/system/bin/sh
# Called by the existing root boot.sh. One detached attempt per kernel boot.
set -eu
set -f
trap '' HUP
D=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
case "$D" in /data/local/adbroot/display_modes/*) ;; *) exit 2;; esac
test "$(id -u)" = 0
test "$(stat -c '%u:%a' "$D")" = 0:700
boot() { cat /proc/sys/kernel/random/boot_id; }
sha() { sha256sum "$1" | awk '{print $1}'; }
BOOT=$(boot)
test "${#BOOT}" = 36
case "$BOOT" in *[!0-9a-f-]*) exit 2;; esac
R=$D/boot-runs/$BOOT
log() { printf 'boot=%s uptime=%s phase=%s\n' "$BOOT" "$(cut -d' ' -f1 /proc/uptime)" "$*" >> "$R/journal"; }
enabled() {
    test -f "$D/boot.enabled" && test ! -L "$D/boot.enabled" &&
    test "$(stat -c '%u:%a' "$D/boot.enabled")" = 0:600 &&
    test "$(cat "$D/boot.enabled")" = 1
}
controller_check() {
    test ! -L "$D/boot-controller.sha256"
    test "$(stat -c '%u:%a' "$D/boot-controller.sha256")" = 0:600
    PIN=$(cat "$D/boot-controller.sha256")
    test "${#PIN}" = 64
    case "$PIN" in *[!0-9a-f]*) exit 2;; esac
    test "$(sha "$D/controller.sh")" = "$PIN"
}
if test "${1:-}" != --worker; then
    enabled || exit 0
    controller_check
    test -x /system/bin/setsid
    mkdir -p "$D/boot-runs"
    chmod 700 "$D/boot-runs"
    # Atomic consume before dispatch. A zygote/launcher restart cannot retry.
    if ! mkdir "$R" 2>/dev/null; then exit 0; fi
    chmod 700 "$R"
    printf '%s\n' "$BOOT" > "$R/boot"
    printf preparing > "$R/state"
    log LAUNCH_BEGIN
    /system/bin/setsid /system/bin/sh "$D/boot_apply.sh" --worker "$BOOT" </dev/null >"$R/worker.log" 2>&1 &
    printf '%s\n' "$!" > "$R/dispatch.pid"
    # The boot ADB PTY must not disappear before setsid+FD detachment happened.
    i=0
    while test "$i" -lt 50; do
        if test -f "$R/started"; then log WORKER_STARTED; exit 0; fi
        if test -f "$R/terminal.exit"; then exit "$(cat "$R/terminal.exit")"; fi
        sleep .1
        i=$((i+1))
    done
    log DISPATCH_UNCONFIRMED_NO_RETRY
    exit 1
fi
test "${2:-}" = "$BOOT"
test "$(stat -c '%u:%a' "$R")" = 0:700
mkdir "$R/worker.claim"
finish() {
    rc=$?
    trap - EXIT
    set +e
    printf '%s\n' "$rc" > "$R/terminal.exit.next"
    mv "$R/terminal.exit.next" "$R/terminal.exit"
    printf terminal > "$R/state"
    log "WORKER_EXIT rc=$rc"
    exit "$rc"
}
trap finish EXIT
printf '%s\n' "$$" > "$R/pid"
awk '{print $22}' /proc/$$/stat > "$R/starttime"
printf started > "$R/started"
printf waiting_services > "$R/state"
controller_check
enabled
# A panic/power loss before successful stabilization must not become a boot loop.
if test -e "$D/boot.pending"; then
    log BLOCKED_PREVIOUS_INCOMPLETE_ATTEMPT
    exit 75
fi
i=0
while test "$i" -lt 90; do
    test "$(boot)" = "$BOOT"
    if test "$(getprop sys.boot_completed)" = 1 &&
       test "$(getprop init.svc.vendor.hwcomposer-2-3)" = running &&
       test "$(getprop init.svc.surfaceflinger)" = running; then break; fi
    sleep 1
    i=$((i+1))
done
test "$i" -lt 90
sh "$D/controller.sh" status > "$R/status-before.txt"
# Existing controller status validates staged files, labels and all namespaces.
ORIGINAL=$(awk -F= '$1=="ORIGINAL_SHA" {print $2}' "$D/expected.conf")
PATCHED=$(awk -F= '$1=="PATCHED_SHA" {print $2}' "$D/expected.conf")
SF_ORIGINAL=$(awk -F= '$1=="SF_ORIGINAL_SHA" {print $2}' "$D/expected.conf")
SF_PATCHED=$(awk -F= '$1=="SF_PATCHED_SHA" {print $2}' "$D/expected.conf")
test "$(sha /vendor/lib/hw/hwcomposer.m7642.so)" = "$ORIGINAL"
test "$(sha /system/lib/libsurfaceflinger.so)" = "$SF_ORIGINAL"
test -z "$(getprop vendor.mstar.override.refresh.rate)"
while IFS=' ' read -r _a _b _c _d target _rest; do
    case "$target" in /vendor/lib/hw/hwcomposer.m7642.so|/system/lib/libsurfaceflinger.so) log BLOCKED_EXISTING_BIND; exit 2;; esac
done < /proc/self/mountinfo
# Never guess ownership of a stale controller lock; stock is the safe fallback.
test ! -e "$D/activation.lock"
# Old-boot receipts otherwise prevent a normal second boot. Archive only exact
# owned tokens, after proving both target paths are stock and unbound.
for name in active.receipt sf.active.receipt activate.once; do
    if test -e "$D/$name"; then
        test -f "$D/$name" && test ! -L "$D/$name"
        # Fixed token grammar below; globbing is disabled for this data split.
        # shellcheck disable=SC2046
        set -- $(cat "$D/$name")
        old_boot=${1:-}
        test "${#old_boot}" = 36 && test "$old_boot" != "$BOOT"
        case "$old_boot" in *[!0-9a-f-]*) exit 2;; esac
        if test "$name" = activate.once; then
            test "$#" = 3 && test "$2" = "$PATCHED" && test "$3" = "$SF_PATCHED"
        elif test "$name" = sf.active.receipt; then
            test "$#" = 2 && test "$2" = "$SF_PATCHED"
        else
            test "$#" = 2 && test "$2" = "$PATCHED"
        fi
        mv "$D/$name" "$R/previous-$name"
    fi
done
enabled
mkdir "$D/boot.pending"
chmod 700 "$D/boot.pending"
printf '%s %s %s\n' "$BOOT" "$PATCHED" "$SF_PATCHED" > "$D/boot.pending/attempt"
printf '%s %s %s\n' "$BOOT" "$PATCHED" "$SF_PATCHED" > "$R/attempt.receipt"
printf activating > "$R/state"
log ATTEMPT_CONSUMED_BEFORE_BIND
sh "$D/controller.sh" arm-exception "$BOOT" --owner-authorized-hal-and-sf-restart
sh "$D/controller.sh" activate-exception "$BOOT" --owner-authorized-hal-and-sf-restart
printf stabilizing > "$R/state"
hwc_pid=$(pidof mstar.hardware.hwcomposer.composer@2.3-service)
sf_pid=$(pidof surfaceflinger)
i=0
while test "$i" -lt 60; do
    test "$(boot)" = "$BOOT"
    test "$(pidof mstar.hardware.hwcomposer.composer@2.3-service)" = "$hwc_pid"
    test "$(pidof surfaceflinger)" = "$sf_pid"
    test "$(getprop init.svc.vendor.hwcomposer-2-3)" = running
    test "$(getprop init.svc.surfaceflinger)" = running
    sleep 1
    i=$((i+1))
done
sh "$D/controller.sh" status > "$R/status-after.txt"
test "$(sh "$D/controller.sh" verify-mapping)" = PATCHED_RX_MAPPED=1
test "$(getprop sys.boot_completed)" = 1
test "$(cat "$D/boot.pending/attempt")" = "$BOOT $PATCHED $SF_PATCHED"
printf '%s %s %s\n' "$BOOT" "$PATCHED" "$SF_PATCHED" > "$R/success.receipt"
rm "$D/boot.pending/attempt"
rmdir "$D/boot.pending"
log LOADED_AND_STABLE
