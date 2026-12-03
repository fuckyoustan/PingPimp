# $1 = off (disable IPv6) | on, $2 = boot (sysctl only) | live (also reset APN and radio)
if [ "$1" = "off" ]; then V=1; P=IP; else V=0; P=IPV4V6; fi
# A live SoftAP is off limits for the live path: rewriting the carrier APN and
# cycling airplane mode under an active hotspot tears the hotspot down (and on
# several ROMs it does not come back by itself - clients then "cannot connect").
APS_ACTIVE=0
if command -v iw >/dev/null 2>&1; then
    iw dev 2>/dev/null | awk '
        $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { found = 1 }
        END { exit !found }
    ' && APS_ACTIVE=1
fi
if [ "$2" != "boot" ] && [ "$APS_ACTIVE" = "1" ]; then
    echo "APACTIVE"
fi
sysctl -w net.ipv6.conf.all.disable_ipv6=$V
sysctl -w net.ipv6.conf.default.disable_ipv6=$V
sysctl -w net.ipv6.conf.lo.disable_ipv6=$V
if [ "$2" != "boot" ] && [ "$APS_ACTIVE" = "0" ]; then
    content update --uri content://telephony/carriers --bind protocol:s:$P --bind roaming_protocol:s:$P
    cmd connectivity airplane-mode enable
    sleep 1
    cmd connectivity airplane-mode disable
fi
