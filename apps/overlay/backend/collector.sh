#!/system/bin/sh
# Supervised read-only collector. Only diagnostic XC PERF is changed temporarily.
set -eu
[ "$(id -u)" = 0 ] || { echo 'collector requires root' >&2; exit 2; }
[ "$#" = 1 ] || { echo 'collector.sh expects one fixed dex path' >&2; exit 2; }
DEX=$1
case "$DEX" in /data/user/0/local.mitv.diagnostics/files/collector/collector.dex|/data/data/local.mitv.diagnostics/files/collector/collector.dex) ;; *) echo 'unexpected collector dex path' >&2; exit 2;; esac
[ -r "$DEX" ] || { echo 'collector dex missing' >&2; exit 2; }
# Vendor MitvWindowManager force-stops a non-system app leaving the foreground
# while it owns a window type 2000..2999 except TYPE_TOAST (2038 = our HUD).
# Whitelist flag 0x2 (popup_dialog_in_background) in
# /data/system/mitv_security_center.xml skips that kill. The vendor cloud config
# sync (com.mitv.cloudcontrol DownloadService ~5 min after boot) rewrites the
# file and drops foreign entries, so re-assert on every collector start, i.e.
# whenever the overlay app is actually used. The edit must keep the XML
# well-formed: on a parse error the vendor deletes the whole file. A missing
# file needs no action (empty whitelist = the kill rule allows everyone).
MSC=/data/system/mitv_security_center.xml
if [ -f "$MSC" ] && ! grep -q 'name="local.mitv.diagnostics"' "$MSC"; then
    sed '/<feature name="popup_dialog_in_background">/a\      <package name="local.mitv.diagnostics" white_list="true"/>' "$MSC" > "$MSC.tmp_collector" \
        && chown system:system "$MSC.tmp_collector" && chmod 600 "$MSC.tmp_collector" \
        && mv "$MSC.tmp_collector" "$MSC" \
        && echo 'whitelist entry added to mitv_security_center.xml' \
        || echo 'whitelist edit failed; leaving file untouched' >&2
else
    echo 'whitelist entry present (or config file absent)'
fi
LOCK=/data/local/tmp/tv-diagnostics-overlay.lock
DEBUG=/sys/kernel/debug/xc/xc_debug_level
level() { sed -n 's/^xc debug level: \(0x[0-9a-fA-F]*\).*$/\1/p' "$DEBUG"; }
umask 077
boot_id=$(cat /proc/sys/kernel/random/boot_id)
valid_boot() { printf '%s\n' "$1" | grep -Eq '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'; }
valid_boot "$boot_id" || { echo 'boot identity unreadable' >&2; exit 2; }
if [ -d "$LOCK" ] && [ ! -L "$LOCK" ] && [ -f "$LOCK/boot" ]; then
    saved_boot=$(cat "$LOCK/boot")
    if valid_boot "$saved_boot" && [ "$saved_boot" != "$boot_id" ]; then
        # No restore of old-boot debug values; those hardware state values expired.
        rm -f "$LOCK/pid" "$LOCK/boot" "$LOCK/original" "$LOCK/enabled"
        rmdir "$LOCK" || { echo 'unexpected stale lock contents' >&2; exit 3; }
    fi
fi
mkdir "$LOCK" 2>/dev/null || {
    # Same-boot stale lock: the previous owner died without its EXIT trap (e.g. the
    # supervising app was SIGKILLed by `adb install -r`). Restore the owned debug
    # toggle exactly like cleanup(), then release the lock and proceed.
    stale_pid=$(cat "$LOCK/pid" 2>/dev/null || true)
    saved_boot=$(cat "$LOCK/boot" 2>/dev/null || true)
    if [ -n "$stale_pid" ] && [ "$saved_boot" = "$boot_id" ] && ! kill -0 "$stale_pid" 2>/dev/null; then
        stale_original=$(cat "$LOCK/original" 2>/dev/null || true)
        stale_enabled=$(cat "$LOCK/enabled" 2>/dev/null || true)
        current=$(level 2>/dev/null || true)
        if [ -n "$stale_original" ] && [ -n "$stale_enabled" ] && [ -n "$current" ] && [ "$((current))" = "$((stale_enabled))" ]; then
            printf '%s\n' "$stale_original" > "$DEBUG" || { echo 'stale-lock restore write failed' >&2; exit 4; }
            restored=$(level 2>/dev/null || true)
            if [ -z "$restored" ] || [ "$((restored))" != "$((stale_original))" ]; then
                echo 'stale-lock XC restoration could not be verified' >&2
                exit 4
            fi
            echo 'stale same-boot lock: owned debug level restored, lock released' >&2
        else
            echo 'stale same-boot lock: debug level differs from owned value; releasing without restore' >&2
        fi
        rm -f "$LOCK/pid" "$LOCK/boot" "$LOCK/original" "$LOCK/enabled"
        rmdir "$LOCK" || { echo 'unexpected stale lock contents' >&2; exit 3; }
    else
        echo 'another collector or incomplete collector cleanup exists' >&2
        exit 3
    fi
    mkdir "$LOCK" 2>/dev/null || { echo 'another collector or incomplete collector cleanup exists' >&2; exit 3; }
}
child=
changed=0
original=
enabled=
cleanup() {
    code=$?
    trap - EXIT HUP INT TERM
    if [ -n "$child" ] && kill -0 "$child" 2>/dev/null; then
        kill -TERM "$child" 2>/dev/null || true
        wait "$child" 2>/dev/null || true
    fi
    if [ "$changed" = 1 ]; then
        current=$(level 2>/dev/null || true)
        if [ -n "$current" ] && [ "$((current))" = "$enabled" ]; then
            printf '%s\n' "$original" > "$DEBUG" || code=4
            restored=$(level 2>/dev/null || true)
            if [ -z "$restored" ] || [ "$((restored))" != "$((original))" ]; then
                echo 'XC diagnostic restoration could not be verified' >&2
                code=4
            fi
        else
            echo 'XC debug level changed externally; leaving external value untouched' >&2
        fi
    fi
    rm -f "$LOCK/pid" "$LOCK/boot" "$LOCK/original" "$LOCK/enabled"
    rmdir "$LOCK" 2>/dev/null || code=4
    exit "$code"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
printf '%s\n' "$$" > "$LOCK/pid"
printf '%s\n' "$boot_id" > "$LOCK/boot"
original=$(level)
case "$original" in 0x[0-9a-fA-F]*) ;; *) echo 'XC debug level unreadable' >&2; exit 2;; esac
[ -n "$original" ] || exit 2
enabled=$((original | 4))
printf '%s\n' "$original" > "$LOCK/original"
printf '%s\n' "$enabled" > "$LOCK/enabled"
if [ "$enabled" != "$((original))" ]; then
    changed=1
    printf '0x%x\n' "$enabled" > "$DEBUG"
    current=$(level)
    [ "$((current))" = "$enabled" ] || { echo 'XC PERF enable verification failed' >&2; exit 2; }
fi
export CLASSPATH=/system/framework/mitvmiddlewareimpl.jar:/system/framework/mitvmiddleware.jar:/system/framework/MitvAPIImpl.jar:"$DEX"
export LD_LIBRARY_PATH=/vendor/lib:/system/lib
if [ -x /system/bin/app_process32 ]; then APP=/system/bin/app_process32; else APP=/system/bin/app_process; fi
# Save stdin BEFORE an asynchronous list: POSIX shells replace fd0 with /dev/null
# before applying its redirections, so <&0 on the child alone still receives EOF.
exec 3<&0
"$APP" /data/local/tmp alita.overlay.Collector "${DEX%/*}/gpu_counters_probe" "${DEX%/*}/game_mode_probe" <&3 3<&- &
child=$!
exec 3<&-
wait "$child"
