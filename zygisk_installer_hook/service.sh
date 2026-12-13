#!/system/bin/sh
MODDIR=${0%/*}

# Ensure takeover flag file has world-readable permissions if present
if [ -f "/data/adb/mplite_takeover_enabled" ]; then
  chmod 0644 "/data/adb/mplite_takeover_enabled"
fi
