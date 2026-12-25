#!/system/bin/sh
[ "${MAGISK_VER_CODE:-0}" -ge 27000 ] || abort "Magisk 27 or later required."
[ "$ARCH" = arm64 ] || abort "PingPimp requires arm64-v8a."
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/pingtweakd" 0 0 0755
