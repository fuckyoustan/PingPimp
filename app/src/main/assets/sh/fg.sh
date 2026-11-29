P=$(cmd activity stack info 1 0 2>/dev/null | grep ',0.*=t' | awk -F'[ /]' '{print $4}')
if [ -z "$P" ]; then
    P=$(dumpsys activity activities 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z0-9_.]*/' | head -n1 | tr -d '/')
fi
echo "$P"
