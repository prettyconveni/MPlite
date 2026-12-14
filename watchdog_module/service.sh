#!/system/bin/sh
# Late-start watchdog. If the takeover flag survived two boots that never reached
# boot_completed, the disabled installer entry is restored before anything else
# can depend on it.
#
# Only the component MPlite itself disables is touched here. An earlier draft
# also re-enabled InstallerX's activity, which is not ours to toggle and made
# `pm` answer "Failure calling service package: Failed transaction", so the
# restore silently did nothing while the state file was cleared anyway. The
# state is now cleared ONLY after dumpsys confirms the component is back.
STATE_DIR=/data/adb/mplite_watchdog
STATE_FILE=$STATE_DIR/state
LOG_FILE=$STATE_DIR/watchdog.log
THRESHOLD=2
COMPONENT=com.android.packageinstaller/.InstallStart
PKG=com.android.packageinstaller
SHORT=InstallStart

[ -f "$STATE_FILE" ] || exit 0
. "$STATE_FILE"

if [ "${fail_count:-0}" -lt "$THRESHOLD" ]; then
    exit 0
fi

# Wait for the package service (busybox-free: `service check` is always there).
i=0
while [ $i -lt 60 ]; do
    if service check package 2>/dev/null | grep -q "found"; then
        break
    fi
    sleep 2
    i=$((i + 1))
done

still_disabled() {
    dumpsys package "$PKG" 2>/dev/null | sed -n '/disabledComponents/,/User /p' | grep -q "$SHORT"
}

restored=0
attempt=0
OUT=/data/adb/mplite_watchdog/last_pm.txt
while [ $attempt -lt 8 ]; do
    # NEVER redirect pm to a file: "pm enable ... >> file" fails on this device with
    # "Failure calling service package: Failed transaction (2147483646)" while the
    # same command piped to a reader succeeds. Capture through a pipe instead.
    pm enable "$COMPONENT" 2>&1 | head -2 > "$OUT"
    sleep 1
    if ! still_disabled; then
        restored=1
        break
    fi
    attempt=$((attempt + 1))
done

if [ "$restored" = "1" ]; then
    {
        echo "fail_count=0"
        echo "disabled_by_mplite=0"
    } > "$STATE_FILE"
    chmod 0644 "$STATE_FILE"
    echo "$(date): watchdog restored $COMPONENT after $attempt retries (fail_count was ${fail_count:-0}) $(cat "$OUT" 2>/dev/null)" >> "$LOG_FILE"
else
    # Keep the counter at/over the threshold so the next boot tries again.
    echo "$(date): watchdog FAILED to restore $COMPONENT, keeping fail_count=${fail_count:-0}" >> "$LOG_FILE"
fi
