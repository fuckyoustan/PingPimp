#!/system/bin/sh
# Runs early in boot, before settings and netd exist, and the module directory is
# deleted right afterwards: keep a copy of the binary and restore once booted.
MODDIR=${0%/*}
DATA=/data/adb/pingpimp

rm -f /data/adb/ksu/bin/PingPimp /data/adb/ap/bin/PingPimp
mkdir -p "$DATA"
cp "$MODDIR/system/bin/PingPimp" "$DATA/restore-bin" || exit 0
chmod 700 "$DATA/restore-bin"

(
    until [ "$(getprop sys.boot_completed)" = 1 ]; do
        sleep 5
    done
    sleep 10
    "$DATA/restore-bin" restore && rm -rf "$DATA"
) >/dev/null 2>&1 &
