#!/system/bin/sh
mod=${0%/*}
touch "$mod/remove"
pid=$(cat /data/adb/pingpimp/daemon.pid 2>/dev/null)
case "$pid" in
    ''|*[!0-9]*) ;;
    *)
        if [ "$(readlink "/proc/$pid/exe")" = /data/adb/pingtweakd/bin/pingtweakd ]; then
            kill "$pid"
            sleep 1
        fi ;;
esac
state=/data/adb/pingpimp
if [ ! -d "$state" ]; then
    rm -rf /data/adb/pingtweakd
    exit 0
fi
# Magisk deletes the module before Android starts the settings and telephony services.
umask 077
hook=/data/adb/service.d/pingtweakd-restore.sh
mkdir -p /data/adb/service.d &&
    cp "$mod/pingtweakd" "$state/restore.new" && chmod 700 "$state/restore.new" &&
    mv -f "$state/restore.new" "$state/restore" &&
    cp "$mod/restore.sh" "$hook.new" && chmod 700 "$hook.new" &&
    mv -f "$hook.new" "$hook" || { echo 'Cannot schedule restore' >> "$state/restore.log"; exit 1; }
