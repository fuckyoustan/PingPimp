#!/system/bin/sh
# PingPimp installer. Variables MODPATH, ARCH, API, KSU, APATCH come from the root manager.

line() { ui_print "======================================"; }
section() { line; ui_print "  $1"; line; }

[ "$ARCH" = arm64 ] || abort "PingPimp requires arm64-v8a."
[ "${API:-0}" -ge 26 ] || abort "Android 8.0 or later required."

verify() {
    digest=$(sha256sum "$MODPATH/$1") || abort "Cannot read $1"
    [ "${digest%% *}" = "$(cat "$MODPATH/$2")" ] || abort "Checksum mismatch: $1"
}
verify system/bin/PingPimp binary.sha256
verify PingPimp.apk apk.sha256

section "MODULE INFORMATION"
ui_print " Name       : $(grep_prop name "$MODPATH/module.prop")"
ui_print " Version    : $(grep_prop version "$MODPATH/module.prop")"
ui_print " Author     : $(grep_prop author "$MODPATH/module.prop")"

section "DEVICE INFORMATION"
ui_print " Model      : $(getprop ro.product.model)"
ui_print " Brand      : $(getprop ro.product.manufacturer)"
ui_print " Android    : $(getprop ro.build.version.release)"
ui_print " Kernel     : $(uname -r)"

if [ "$APATCH" = true ]; then
    root="APatch $APATCH_VER_CODE"
elif [ "$KSU" = true ]; then
    root="KernelSU $KSU_VER_CODE"
else
    root="Magisk $MAGISK_VER ($MAGISK_VER_CODE)"
fi
ui_print " Root       : $root"

# Prints "webui" or "app". No key within CHOICE_TIMEOUT seconds means "app".
choose_ui() {
    deadline=$(($(date +%s) + ${CHOICE_TIMEOUT:-60}))
    while [ "$(date +%s)" -lt "$deadline" ]; do
        event=$(timeout 1 getevent -qlc 1 2>/dev/null)
        case "$event" in
            *KEY_VOLUMEUP*DOWN*) echo webui; return ;;
            *KEY_VOLUMEDOWN*DOWN*) echo app; return ;;
        esac
    done
    echo app
}

section "CHOOSE YOUR INTERFACE"
ui_print " Volume UP   : WebUI"
ui_print "               (Merge is NOT available in WebUI)"
ui_print " Volume DOWN : Application (includes Merge)"
ui_print " No choice within 60 seconds = Application"
ui=$(choose_ui)

mkdir -p /data/adb/pingpimp
chmod 700 /data/adb/pingpimp
echo "$ui" > /data/adb/pingpimp/ui

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/system/bin/PingPimp" 0 0 0755
for file in service.sh action.sh uninstall.sh; do
    set_perm "$MODPATH/$file" 0 0 0755
done

if [ "$ui" = webui ]; then
    ui_print " Selected: WebUI. Merge is not available."
    if [ "$KSU" != true ] && [ "$APATCH" != true ]; then
        ui_print " Magisk has no built-in WebUI."
        ui_print " Install KsuWebUI or WebUI X to open it."
    fi
else
    ui_print " Selected: Application"
    rm -rf "$MODPATH/webroot"
    # Package Manager cannot read the module directory on some ROMs, so stream it.
    if pm install -r -S "$(wc -c < "$MODPATH/PingPimp.apk")" < "$MODPATH/PingPimp.apk" >/dev/null 2>&1; then
        ui_print " PingPimp app installed"
    else
        ui_print " ! App install failed (different signature?)."
        ui_print " ! Extract PingPimp.apk from this ZIP and install it manually."
    fi
fi

# KernelSU/APatch may not mount system/ without a metamodule: also expose the binary on su's PATH.
for dir in /data/adb/ksu/bin /data/adb/ap/bin; do
    if [ -d "$dir" ]; then
        ln -sf /data/adb/modules/PingPimp/system/bin/PingPimp "$dir/PingPimp"
    fi
done

line
ui_print " Installation successful. Reboot to start PingPimp."
ui_print " Telegram: https://t.me/EverythingAboutArchive"
line
