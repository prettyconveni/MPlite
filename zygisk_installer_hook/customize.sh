#!/system/bin/sh
SKIPUNZIP=0

ui_print "*********************************************"
ui_print "  MPlite System Installer Takeover (Zygisk)  "
ui_print "*********************************************"

if [ "$BOOTMODE" != "true" ]; then
  abort "! Please install this module in Magisk / KernelSU / APatch Manager."
fi

ui_print "- Extracting Zygisk libraries..."
set_perm_recursive "$MODPATH" 0 0 0755 0644

if [ ! -f "/data/adb/mplite_takeover_enabled" ]; then
  touch "/data/adb/mplite_takeover_enabled"
  chmod 0644 "/data/adb/mplite_takeover_enabled"
fi

ui_print "- Installation complete. Reboot to activate system_server hook."
