#!/system/bin/sh
umask 077
mod=${0%/*}
bin=$mod/system/bin/PingPimp
dir=/data/adb/pingtweakd
log=$dir/daemon.log
mkdir -p "$dir" /data/adb/pingpimp || exit 1

record() {
    echo "$(date) $*" >> "$log"
    tail -n 100 "$log" > "$log.new" && mv -f "$log.new" "$log"
}

digest=$(sha256sum "$bin") || exit 1
if [ "${digest%% *}" != "$(cat "$mod/binary.sha256")" ]; then
    record 'PingPimp checksum mismatch'
    exit 1
fi
for attempt in 1 2 3 4; do
    [ ! -f "$mod/remove" ] && [ ! -f "$mod/disable" ] || exit 0
    record "Starting PingPimp (attempt $attempt)"
    "$bin" daemon </dev/null >> "$log" 2>&1
    code=$?
    [ "$code" -eq 0 ] && exit 0
    record "PingPimp exited ($code)"
    [ "$attempt" -lt 4 ] && sleep 5
done
exit 1
