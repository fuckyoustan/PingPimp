# $1 = off (GRO/GSO disabled) | on (restored)
if ! command -v ethtool >/dev/null 2>&1; then
    echo "UNSUPPORTED"
else
    if [ "$1" = "off" ]; then V=off; else V=on; fi
    ok=0
    total=0
    for p in /sys/class/net/*; do
        n="${p##*/}"
        case "$n" in
            wlan*|eth*|rmnet*|ccmni*|radio*) ;;
            *) continue ;;
        esac
        total=$((total + 1))
        ethtool -K "$n" gro $V gso $V 2>/dev/null && ok=$((ok + 1))
    done
    echo "RESULT $ok $total"
fi
