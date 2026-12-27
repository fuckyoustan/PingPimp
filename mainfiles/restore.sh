#!/system/bin/sh
umask 077
state=/data/adb/pingpimp
hook=/data/adb/service.d/pingtweakd-restore.sh
for i in $(seq 1 120); do
    if [ "$(getprop sys.boot_completed)" = 1 ]; then
        [ ! -d /data/adb/modules/pingtweakd ] || exit 0
        if "$state/restore" daemon --restore >> "$state/restore.log" 2>&1; then
            rm -f "$hook" && rm -rf /data/adb/pingtweakd "$state"
            exit $?
        fi
        echo 'Restore incomplete, retrying next boot' >> "$state/restore.log"
        exit 1
    fi
    sleep 5
done
echo 'Android not ready, retrying next boot' >> "$state/restore.log"
exit 1
