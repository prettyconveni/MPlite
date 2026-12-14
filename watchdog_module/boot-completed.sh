#!/system/bin/sh
# Reaching boot_completed means this boot is healthy: clear the failure counter
# but keep the takeover flags (including the competing installer that was
# disabled) so the next boot is counted from zero and a later rollback still
# knows everything it has to restore.
STATE_DIR=/data/adb/mplite_watchdog
STATE_FILE=$STATE_DIR/state

[ -f "$STATE_FILE" ] || exit 0
. "$STATE_FILE"

{
    echo "fail_count=0"
    echo "disabled_by_mplite=${disabled_by_mplite:-0}"
    echo "also_disabled=${also_disabled:-}"
} > "$STATE_FILE"
chmod 0644 "$STATE_FILE"
