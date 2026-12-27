#!/system/bin/sh

ui_print "======================================"
ui_print "           ROOT ENVIRONMENT            "
ui_print "======================================"
if [ -n "${APATCH:-}" ]; then
    ROOT_METHOD="APatch"
    ROOT_VERSION="${APATCH_VER:-unknown} (${APATCH_VER_CODE:-unknown})"
elif [ -n "${KSU:-}" ]; then
    if [ -n "${KSU_NEXT:-}" ]; then
        ROOT_METHOD="KernelSU Next"
    else
        ROOT_METHOD="KernelSU"
    fi
    ROOT_VERSION="${KSU_KERNEL_VER_CODE:-unknown} (${KSU_VER_CODE:-unknown})"
elif [ -n "${MAGISK_VER_CODE:-}" ]; then
    ROOT_METHOD="Magisk"
    ROOT_VERSION="${MAGISK_VER:-unknown} (${MAGISK_VER_CODE})"
else
    abort "Unsupported root manager: Magisk, APatch, KernelSU, or KernelSU Next required."
fi
ui_print " Method     : ${ROOT_METHOD}"
ui_print " Version    : ${ROOT_VERSION}"

case "${ARCH:-}" in
    arm64)
        PAYLOAD="system/bin/PingPimp-arm64"
        PAYLOAD_CHECKSUM="binary-arm64.sha256"
        ;;
    arm)
        PAYLOAD="system/bin/PingPimp-arm"
        PAYLOAD_CHECKSUM="binary-arm.sha256"
        ;;
    *)
        abort "PingPimp requires arm64-v8a or armeabi-v7a (ARCH=arm64 or arm)."
        ;;
esac
[ "${API:-0}" -ge 26 ] || abort "Android 8 or later required."
for file in action.sh post-fs-data.sh service.sh uninstall.sh restore.sh; do
    [ -s "$MODPATH/$file" ] || abort "Missing $file"
done
verify_payload() {
    digest=$(sha256sum "$MODPATH/$1") || abort "Cannot read $1"
    expected=$(cat "$MODPATH/$2.sha256") || abort "Missing $2 checksum"
    [ "${digest%% *}" = "$expected" ] || abort "Checksum mismatch: $1"
}
verify_payload "$PAYLOAD" "${PAYLOAD_CHECKSUM%.sha256}"
cp "$MODPATH/$PAYLOAD" "$MODPATH/system/bin/PingPimp" || abort "Cannot select $PAYLOAD"
cp "$MODPATH/$PAYLOAD_CHECKSUM" "$MODPATH/binary.sha256" || abort "Cannot select $PAYLOAD_CHECKSUM"
rm -f "$MODPATH/system/bin/PingPimp-arm64" "$MODPATH/system/bin/PingPimp-arm" \
    "$MODPATH/binary-arm64.sha256" "$MODPATH/binary-arm.sha256"
verify_payload system/bin/PingPimp binary
verify_payload PingPimp.apk apk
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/system/bin/PingPimp" 0 0 0755
for file in action.sh post-fs-data.sh service.sh uninstall.sh restore.sh; do
    set_perm "$MODPATH/$file" 0 0 0755
done

if [ "$ROOT_METHOD" = APatch ] || [ "$ROOT_METHOD" = KernelSU ] || [ "$ROOT_METHOD" = "KernelSU Next" ]; then
    touch "$MODPATH/skip_mount"
    for dir in /data/adb/ap/bin /data/adb/ksu/bin; do
        [ -d "$dir" ] || continue
        ln -sf "$MODPATH/system/bin/PingPimp" "$dir/PingPimp"
        ui_print "  + $dir/PingPimp -> $MODPATH/system/bin/PingPimp"
    done
fi

# Package Manager cannot open a file inside Magisk's private directory on some ROMs.
if timeout 60 pm install -r -S "$(wc -c < "$MODPATH/PingPimp.apk")" < "$MODPATH/PingPimp.apk"; then
    ui_print "Manager installed. Open PingPimp after reboot to transfer backups."
else
    ui_print "Manager unavailable. Extract PingPimp.apk from this ZIP and install it manually."
    ui_print "Keep the old app data. Updates require the same signing key."
fi
