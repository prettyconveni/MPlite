#!/system/bin/sh
# Late-start watchdog. If the takeover flag survived two boots that never reached
# boot_completed, every component MPlite disabled is restored before anything
# else can depend on it.
#
# Two components can be involved: the platform installer entry (always) and a
# competing third-party installer activity that held the APK default (recorded in
# also_disabled). Only those are touched — re-enabling InstallerX unconditionally
# was a bug: it is not ours to toggle and made `pm` answer "Failure calling
# service package: Failed transaction", so the restore silently did nothing while
# the state file was cleared anyway. The state is now cleared ONLY after dumpsys
# confirms every component is back.
STATE_DIR=/data/adb/mplite_watchdog
STATE_FILE=$STATE_DIR/state
LOG_FILE=$STATE_DIR/watchdog.log
OUT_FILE=$STATE_DIR/last_pm.txt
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

# The competing installer (if any) must also come back; check its package the
# same way, keyed off the class name recorded in also_disabled.
also_still_disabled() {
    [ -z "${also_disabled:-}" ] && return 1
    p=${also_disabled%%/*}
    c=${also_disabled##*/}
    dumpsys package "$p" 2>/dev/null | sed -n '/disabledComponents/,/User /p' | grep -q "$c"
}

restored=0
attempt=0
while [ $attempt -lt 8 ]; do
    # NEVER redirect pm to a file: "pm enable ... >> file" fails on this device with
    # "Failure calling service package: Failed transaction (2147483646)" while the
    # same command piped to a reader succeeds. Capture through a pipe instead.
    pm enable "$COMPONENT" 2>&1 | head -2 > "$OUT_FILE"
    if [ -n "${also_disabled:-}" ]; then
        pm enable "$also_disabled" 2>&1 | head -2 >> "$OUT_FILE"
    fi
    sleep 1
    if ! still_disabled && ! also_still_disabled; then
        restored=1
        break
    fi
    attempt=$((attempt + 1))
done

if [ "$restored" = "1" ]; then
    {
        echo "fail_count=0"
        echo "disabled_by_mplite=0"
        echo "also_disabled="
    } > "$STATE_FILE"
    chmod 0644 "$STATE_FILE"
    echo "$(date): watchdog restored $COMPONENT and '${also_disabled:-}' after $attempt retries (fail_count was ${fail_count:-0}) $(cat "$OUT_FILE" 2>/dev/null)" >> "$LOG_FILE"
else
    # Keep the counter at/over the threshold so the next boot tries again.
    echo "$(date): watchdog FAILED to restore entries, keeping fail_count=${fail_count:-0}" >> "$LOG_FILE"
fi
