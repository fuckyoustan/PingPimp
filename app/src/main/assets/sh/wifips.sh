# $1 = off (power save disabled, low jitter) | on (restored)
# Only client-mode (managed) Wi-Fi interfaces are touched. A live SoftAP /
# hotspot interface is strictly off limits: drivers that accept the power
# save command on an AP interface stop answering client associations, which
# is exactly the "hotspot on but nobody can connect" failure.
if ! command -v iw >/dev/null 2>&1; then
    echo "UNSUPPORTED"
else
    # Interfaces acting as AP right now (hotspot / Wi-Fi Direct GO).
    APS=$(iw dev 2>/dev/null | awk '
        $1 == "Interface" { n = $2 }
        $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") print n }
    ')
    is_ap() { for a in $APS; do [ "$a" = "$1" ] && return 0; done; return 1; }

    # Interface carrying the default route. Field 5 is NOT the interface: it
    # is the gateway, table number or source IP depending on the route, so
    # the old $5 parse made the wlan0 fallback fire almost unconditionally.
    IF=$(ip route get 1.1.1.1 2>/dev/null | awk '{for (i = 1; i < NF; i++) if ($i == "dev") { print $(i + 1); exit }}')
    if [ -z "$IF" ] || [ "${IF#wlan}" = "$IF" ] || is_ap "$IF"; then
        # Uplink is not Wi-Fi (or is the AP itself): any managed Wi-Fi iface.
        IF=""
        for n in $(iw dev 2>/dev/null | awk '$1 == "Interface" { print $2 }'); do
            [ "${n#wlan}" != "$n" ] || continue
            is_ap "$n" && continue
            T=$(iw dev "$n" info 2>/dev/null | awk '$1 == "type" { print $2; exit }')
            if [ "$T" = "managed" ]; then IF="$n"; break; fi
        done
    fi
    if [ -z "$IF" ]; then
        echo "SKIP"
    elif iw dev "$IF" set power_save "$1" >/dev/null 2>&1; then
        echo "OK $IF"
    else
        echo "REJECTED $IF"
    fi
fi
