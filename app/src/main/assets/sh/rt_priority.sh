# $1 = boost (renice -10) | restore (renice 0) - default boost
# Exact process-name matching: `pgrep -f "rild|netd"` also matched any process
# whose command line merely contained those words (including the tuning shell
# that was about to run this very script text).
if [ "$1" = "restore" ]; then N=0; else N=-10; fi
failed=0
total=0
for name in rild netd; do
    for pid in $(pgrep -x "$name" 2>/dev/null); do
        total=$((total + 1))
        renice -n $N -p "$pid" >/dev/null 2>&1 || failed=$((failed + 1))
    done
done
echo "RESULT $failed $total"
