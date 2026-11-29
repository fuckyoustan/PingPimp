# $1 = off (disable IPv6) | on, $2 = boot (sysctl only) | live (also reset APN and radio)
if [ "$1" = "off" ]; then V=1; P=IP; else V=0; P=IPV4V6; fi
sysctl -w net.ipv6.conf.all.disable_ipv6=$V
sysctl -w net.ipv6.conf.default.disable_ipv6=$V
sysctl -w net.ipv6.conf.lo.disable_ipv6=$V
if [ "$2" != "boot" ]; then
    content update --uri content://telephony/carriers --bind protocol:s:$P --bind roaming_protocol:s:$P
    cmd connectivity airplane-mode enable
    sleep 1
    cmd connectivity airplane-mode disable
fi
