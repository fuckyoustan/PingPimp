# $1 = off (GRO/GSO disabled) | on (restored)
# A live SoftAP / P2P-GO interface is skipped: changing offload flags under
# an active hotspot disturbs its data path on some drivers.
if ! command -v ethtool >/dev/null 2>&1; then
    echo "UNSUPPORTED"
else
    APS=$(iw dev 2>/dev/null | awk '
        $1 == "Interface" { n = $2 }
        $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") print n }
    ')
    is_ap() { for a in $APS; do [ "$a" = "$1" ] && return 0; done; return 1; }
    if [ "$1" = "off" ]; then V=off; else V=on; fi
    ok=0
    total=0
    for p in /sys/class/net/*; do
        n="${p##*/}"
        case "$n" in
            wlan*|eth*|rmnet*|ccmni*|radio*) ;;
            *) continue ;;
        esac
        is_ap "$n" && continue
        total=$((total + 1))
        ethtool -K "$n" gro $V gso $V 2>/dev/null && ok=$((ok + 1))
    done
    echo "RESULT $ok $total"
fi
