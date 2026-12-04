# Foreground package. The old `cmd activity stack info` probe is gone: that
# command was removed in Android 11 and its parse could return garbage.
# dumpsys topResumedActivity/mResumedActivity works from Android 9 up.
P=$(dumpsys activity activities 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z0-9_.]*/' | head -n1 | tr -d '/')
echo "$P"
