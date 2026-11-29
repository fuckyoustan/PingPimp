for pid in $(pgrep -f "rild|netd"); do
    renice -n -10 -p "$pid" >/dev/null 2>&1
done
echo done
