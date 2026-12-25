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
if [ -f /data/adb/pingpimp/config.json ]; then
    "$mod/pingtweakd" daemon --restore || exit 1
fi
rm -rf /data/adb/pingtweakd /data/adb/pingpimp
