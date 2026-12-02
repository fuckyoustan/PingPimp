# Remove the root qdisc from every shaped interface. A live SoftAP / P2P-GO
# interface is skipped: deleting qdiscs under an active hotspot breaks the
# association and DHCP path of its tethered clients.
APS=$(iw dev 2>/dev/null | awk '
    $1 == "Interface" { n = $2 }
    $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") print n }
')
is_ap() { for a in $APS; do [ "$a" = "$1" ] && return 0; done; return 1; }
CLEARED=0
for p in /sys/class/net/*; do
    n="${p##*/}"
    [ "$n" = "lo" ] && continue
    is_ap "$n" && continue
    tc qdisc del dev "$n" root 2>/dev/null && CLEARED=$((CLEARED + 1))
done
echo "CLEARED $CLEARED"
