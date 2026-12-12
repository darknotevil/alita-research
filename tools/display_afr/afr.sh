#!/system/bin/sh
# One-shot native100/120 policy; no resident process and no frequency feedback.
# Runtime install: /data/local/adbroot/display_afr/afr.sh
set -eu
AFR_DIR=/data/local/adbroot/display_afr
AFR_STATE=$AFR_DIR/state
DMS=/proc/utopia_mdb/dms
PQ=/data/local/tmp/pq
[ "$(id -u)" = 0 ] || { echo 'root required' >&2; exit 1; }
mkdir -p "$AFR_STATE"
umask 077

memc_read() {
    "$PQ" g_video__vid_mjc_switch
    "$PQ" g_video__vid_mjc_effect
}
memc_is_off() {
    values=$(memc_read) || return 1
    printf '%s\n' "$values"
    printf '%s\n' "$values" | grep -q '^g_video__vid_mjc_switch BEFORE=0$' &&
    printf '%s\n' "$values" | grep -q '^g_video__vid_mjc_effect BEFORE=0$'
}
status() {
    if [ -f "$AFR_STATE/enabled" ]; then echo desired=adaptive100_120; else echo desired=disabled; fi
    echo xc_policy=original_vendor_table_required_not_modified_by_this_tool
    echo memc_scope=current_input_group_and_picture_mode_only
    memc_read || echo memc_read_failed=1
    if [ -f "$AFR_STATE/last-request" ]; then cat "$AFR_STATE/last-request"; fi
    echo requested_dms_actual=requires_host_status_readback
    echo effective_window=requires_host_status_readback_and_active_native_video
    echo transitions=consumed_on_native_window_reconfiguration
}
require_baseline() {
    [ -f "$AFR_DIR/baseline.json" ] || { echo 'Missing host-verified baseline.json' >&2; exit 1; }
    # Host installer accepts only DEFAULT/force0 and preserves this receipt.
    [ "$(cat "$AFR_DIR/baseline.mode")" = DEFAULT ] || { echo 'Unsupported baseline mode' >&2; exit 1; }
}
request() {
    mode=$1
    [ -w "$DMS" ] || { echo 'DMS interface unavailable' >&2; return 1; }
    printf 'SWFRC %s\n' "$mode" > "$DMS" || return 1
    { echo "last_requested_mode=$mode"; echo "request_boot_id=$(cat /proc/sys/kernel/random/boot_id)"; echo "request_uptime=$(cut -d' ' -f1 /proc/uptime)"; echo request_write_completed=1; } > "$AFR_STATE/last-request.new"
    mv "$AFR_STATE/last-request.new" "$AFR_STATE/last-request"
    echo "Requested $mode; effective window requires fresh readback after natural reconfiguration."
}
case ${1:-status} in
    status) status; exit 0 ;;
    enable|disable|boot) ;;
    *) echo 'usage: afr.sh enable|disable|status|boot' >&2; exit 2 ;;
esac
boot_id=$(cat /proc/sys/kernel/random/boot_id)
if [ -d "$AFR_STATE/lock" ] && [ -f "$AFR_STATE/lock/boot" ]; then
    lock_boot=$(cat "$AFR_STATE/lock/boot")
    if [ -n "$lock_boot" ] && [ "$lock_boot" != "$boot_id" ]; then
        rm -f "$AFR_STATE/lock/boot"
        rmdir "$AFR_STATE/lock" || exit 1
    fi
fi
mkdir "$AFR_STATE/lock" 2>/dev/null || { echo 'Another action or incomplete same-boot lock exists; inspect before retry' >&2; exit 1; }
printf '%s\n' "$boot_id" > "$AFR_STATE/lock/boot"
trap 'rm -f "$AFR_STATE/lock/boot"; rmdir "$AFR_STATE/lock"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
require_baseline
case $1 in
    enable)
        memc_is_off || { echo 'Current-source MEMC is not verified off; no PQ values changed' >&2; exit 1; }
        # Persist intent before request, so interruption can be recovered at boot.
        : > "$AFR_STATE/enabled"
        request OFF
        ;;
    boot)
        if [ -f "$AFR_STATE/enabled" ]; then
            memc_is_off || { echo 'Boot apply skipped: current-source MEMC not off/readable' >&2; exit 1; }
            request OFF
        else echo 'AFR disabled; no request'; fi
        ;;
    disable)
        # Remove persistence first, even if current driver request fails.
        rm -f "$AFR_STATE/enabled"
        request DEFAULT
        ;;
esac
