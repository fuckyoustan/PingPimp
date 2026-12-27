#!/system/bin/sh
MODDIR=${0%/*}
BIN=$MODDIR/system/bin/PingPimp
DATA=/data/adb/pingpimp

until [ "$(getprop sys.boot_completed)" = 1 ]; do
    sleep 5
done
sleep 5

umask 077
mkdir -p "$DATA"
# "Apply on boot" off: the daemon starts but waits for an explicit apply.
"$BIN" boot-pause

for attempt in 1 2 3 4; do
    if [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
        break
    fi
    "$BIN" daemon </dev/null >>"$DATA/daemon.err" 2>&1 && break
    sleep 5
done
