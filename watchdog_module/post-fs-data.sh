#!/system/bin/sh
# Runs before zygote/package service. Only counts: pm is useless here.
STATE_DIR=/data/adb/mplite_watchdog
STATE_FILE=$STATE_DIR/state
mkdir -p "$STATE_DIR"
chmod 0755 "$STATE_DIR"

fail_count=0
disabled_by_mplite=0
[ -f "$STATE_FILE" ] && . "$STATE_FILE"

if [ "$disabled_by_mplite" = "1" ]; then
    fail_count=$((fail_count + 1))
    {
        echo "fail_count=$fail_count"
        echo "disabled_by_mplite=1"
    } > "$STATE_FILE"
    chmod 0644 "$STATE_FILE"
fi
