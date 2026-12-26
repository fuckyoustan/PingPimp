#!/system/bin/sh
[ "${MAGISK_VER_CODE:-0}" -ge 27000 ] || abort "Magisk 27 or later required."
[ "$ARCH" = arm64 ] || abort "PingPimp requires arm64-v8a."
[ "${API:-0}" -ge 26 ] || abort "Android 8 or later required."
for file in action.sh post-fs-data.sh service.sh uninstall.sh restore.sh; do
    [ -s "$MODPATH/$file" ] || abort "Missing $file"
done
verify_payload() {
    digest=$(sha256sum "$MODPATH/$1") || abort "Cannot read $1"
    expected=$(cat "$MODPATH/$2.sha256") || abort "Missing $2 checksum"
    [ "${digest%% *}" = "$expected" ] || abort "Checksum mismatch: $1"
}
verify_payload system/bin/PingPimp binary
verify_payload PingPimp.apk apk
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/system/bin/PingPimp" 0 0 0755
for file in action.sh post-fs-data.sh service.sh uninstall.sh restore.sh; do
    set_perm "$MODPATH/$file" 0 0 0755
done
# Package Manager cannot open a file inside Magisk's private directory on some ROMs.
if timeout 60 pm install -r -S "$(wc -c < "$MODPATH/PingPimp.apk")" < "$MODPATH/PingPimp.apk"; then
    ui_print "Manager installed. Open PingPimp after reboot to transfer backups."
else
    ui_print "Manager unavailable. Extract PingPimp.apk from this ZIP and install it manually."
    ui_print "Keep the old app data. Updates require the same signing key."
fi
