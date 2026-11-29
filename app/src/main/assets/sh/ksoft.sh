# $1 = boost | restore
if [ "$1" = "boost" ]; then N=-20; else N=0; fi
failed=0
for pid in $(pgrep ksoftirqd); do
    renice -n $N -p $pid >/dev/null 2>&1 || failed=1
done
echo "RESULT $failed"
