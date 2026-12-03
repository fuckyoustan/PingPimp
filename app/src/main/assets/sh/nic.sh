# $1 = off (GRO/GSO disabled) | on (restored)
# A live SoftAP / P2P-GO interface is skipped: changing offload flags under
# an active hotspot disturbs its data path on some drivers.
if ! command -v ethtool >/dev/null 2>&1; then
    echo "UNSUPPORTED"
else
    APS=""
    if command -v iw >/dev/null 2>&1; then
        APS=$(iw dev 2>/dev/null | awk '
            $1 == "Interface" { n = $2 }
            $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") print n }
        ')
    fi
    # Without iw the SoftAP interfaces are invisible: wlan* (which may well be
    # the hotspot itself) is skipped so the tethering path is never disturbed.
    is_ap() { for a in $APS; do [ "$a" = "$1" ] && return 0; done; return 1; }
    skip_iface() {
        if [ -n "$APS" ]; then
            is_ap "$1" && return 0
            return 1
        fi
        case "$1" in wlan*) return 0 ;; esac
        return 1
    }
    if [ "$1" = "off" ]; then V=off; else V=on; fi
    ok=0
    total=0
    for p in /sys/class/net/*; do
        n="${p##*/}"
        case "$n" in
            wlan*|eth*|rmnet*|ccmni*|radio*) ;;
            *) continue ;;
        esac
        skip_iface "$n" && continue
        total=$((total + 1))
        ethtool -K "$n" gro $V gso $V 2>/dev/null && ok=$((ok + 1))
    done
    echo "RESULT $ok $total"
fi
