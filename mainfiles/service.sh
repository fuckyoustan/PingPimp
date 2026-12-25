#!/system/bin/sh
mod=${0%/*}
dir=/data/adb/pingtweakd
bin=$dir/bin/pingtweakd
log=$dir/daemon.log
umask 077
for i in $(seq 1 60); do
    [ -d /data/adb ] && break
    sleep 1
done
mkdir -p "$dir/bin" /data/adb/pingpimp || exit 1

record() {
    echo "$(date) $*" >> "$log"
    tail -n 100 "$log" > "$log.new" && mv -f "$log.new" "$log"
}

case ",$(getprop ro.product.cpu.abilist)," in
    *,arm64-v8a,*) ;;
    *) record 'arm64-v8a required'; exit 1 ;;
esac

apk=
for i in $(seq 1 60); do
    apk=$(pm path org.pingpimp 2>/dev/null | sed -n 's/^package:\(\/data\/app\/.*\/base.apk\)$/\1/p')
    [ -f "$apk" ] && break
    sleep 1
done
if [ ! -f "$apk" ]; then record 'Install PingPimp and reboot'; exit 0; fi
digest=$(sha256sum "$apk") || exit 1
if [ "${digest%% *}" != "$(cat "$mod/apk.sha256")" ]; then
    record 'APK mismatch: install the matching module and reboot'
    exit 1
fi
if ! unzip -p "$apk" lib/arm64-v8a/libpingtweak.so > "$bin.new" || ! cmp -s "$bin.new" "$mod/pingtweakd"; then
    rm -f "$bin.new"
    record 'Daemon extraction or verification failed'
    exit 1
fi
chown 0:0 "$bin.new" && chmod 755 "$bin.new" && mv -f "$bin.new" "$bin" || exit 1
record 'Starting pingtweakd'
while [ -x "$bin" ] && [ ! -f "$mod/remove" ] && [ ! -f "$mod/disable" ]; do
    "$bin" daemon </dev/null >> "$log" 2>&1
    code=$?
    [ "$code" -eq 0 ] && break
    [ -d "$dir" ] || break
    record "Daemon exited ($code), retrying in 5 seconds"
    sleep 5
done
