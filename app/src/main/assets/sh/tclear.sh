# Remove the root qdisc from every shaped interface. A live SoftAP / P2P-GO
# interface is skipped: deleting qdiscs under an active hotspot breaks the
# association and DHCP path of its tethered clients. Without iw the AP
# interfaces cannot be seen, so wlan*/ap*/swlan*/p2p* are left untouched too
# instead of the hotspot protection quietly dying.
# Only qdisc trees this app built (cake/prio/fq_codel with handle 1:) are
# removed: foreign root qdiscs (vendor mq, fq, fq_codel defaults) stay in
# place.
APS=""
if command -v iw >/dev/null 2>&1; then
    APS=$(iw dev 2>/dev/null | awk '
        $1 == "Interface" { n = $2 }
        $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") print n }
    ')
fi
is_ap() { for a in $APS; do [ "$a" = "$1" ] && return 0; done; return 1; }
skip_iface() {
    if [ -n "$APS" ]; then
        is_ap "$1" && return 0
        return 1
    fi
    case "$1" in wlan*|ap*|swlan*|p2p*) return 0 ;; esac
    return 1
}
CLEARED=0
for p in /sys/class/net/*; do
    n="${p##*/}"
    [ "$n" = "lo" ] && continue
    skip_iface "$n" && continue
    tc qdisc show dev "$n" root 2>/dev/null | grep -qE 'qdisc (cake|prio|fq_codel) 1:' || continue
    tc qdisc del dev "$n" root 2>/dev/null && CLEARED=$((CLEARED + 1))
done
echo "CLEARED $CLEARED"
