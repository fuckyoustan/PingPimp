# $1 = activity (game|...), $2 = fq_codel limit, $3 = fq_codel flows
# Shapes the interface carrying the default route. Field 5 of "ip route get"
# is NOT the interface (it is the gateway/table/src), so parse the token
# after "dev" instead. A live SoftAP is never shaped: DHCP and association
# traffic of tethered clients must not pass through a shaper.
#
# txqueuelen is deliberately NOT written here anymore: adapt() owns it. The
# old 500/1000 here fought the 2000/3000 there and re-inflated the queue on
# every tick - bufferbloat by tug of war.
IFACE=$(ip route get 1.1.1.1 2>/dev/null | awk '{for (i = 1; i < NF; i++) if ($i == "dev") { print $(i + 1); exit }}')
ap_iface() {
    T=$(iw dev "$1" info 2>/dev/null | awk '$1 == "type" { print $2; exit }')
    case "$T" in AP|AP_VLAN|P2P-GO) return 0 ;; *) return 1 ;; esac
}
if [ -z "$IFACE" ] || ap_iface "$IFACE"; then
    echo "NOIFACE"
else
    ACT="$1"
    if [ "$ACT" = "game" ]; then
        # Stay near stock fq_codel: the old target 1ms interval 10ms limit 64
        # dropped perfectly good packets on Wi-Fi/cellular and read as lag
        # spikes on every burst.
        LIMIT=256; FLOWS=512; INTERVAL=50ms; TARGET=5ms
    else
        LIMIT="$2"; FLOWS="$3"; INTERVAL=100ms; TARGET=5ms
    fi
    tc qdisc del dev $IFACE root 2>/dev/null
    if tc qdisc add dev lo root cake >/dev/null 2>&1; then
        HAS_CAKE=1
        tc qdisc del dev lo root >/dev/null 2>&1
    else
        HAS_CAKE=0
    fi
    if [ "$HAS_CAKE" -eq 1 ]; then
        # diffserv (not besteffort) so the DSCP 46 marks of boosted apps land
        # in CAKE's priority tin - besteffort ignored them, which made the
        # whole boost path inert. No bandwidth keyword either: the old
        # hard 50mbit game cap throttled every link faster than that; CAKE's
        # flow isolation + AQM work fine unshaped.
        if tc qdisc add dev $IFACE root handle 1: cake diffserv4 nat 2>/dev/null || \
           tc qdisc add dev $IFACE root handle 1: cake nat 2>/dev/null || \
           tc qdisc add dev $IFACE root handle 1: cake 2>/dev/null; then
            # fw MARK steering only works on the classful prio tree below; under
            # CAKE the mark is inert (kept so both paths share one filter set).
            tc filter add dev $IFACE parent 1: protocol ip prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
            tc filter add dev $IFACE parent 1: protocol ipv6 prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
            tc filter add dev $IFACE parent 1: protocol ip prio 2 u32 match ip tos 0xb8 0xfc flowid 1:1 2>/dev/null
            echo "CAKE $IFACE"
        else
            echo "QDISCFAIL $IFACE"
        fi
    else
        if tc qdisc add dev $IFACE root handle 1: prio bands 3 priomap 1 2 2 2 1 2 0 0 1 1 1 1 1 1 1 1 2>/dev/null; then
            tc qdisc add dev $IFACE parent 1:1 handle 10: fq_codel quantum 1514 limit $LIMIT flows $FLOWS interval $INTERVAL target $TARGET noecn 2>/dev/null
            tc qdisc add dev $IFACE parent 1:2 handle 20: fq_codel quantum 1514 limit $LIMIT flows $FLOWS interval 100ms target 5ms noecn 2>/dev/null
            tc qdisc add dev $IFACE parent 1:3 handle 30: fq_codel quantum 1514 limit $((LIMIT * 4)) flows $FLOWS interval 100ms target 10ms noecn 2>/dev/null
            tc filter add dev $IFACE parent 1: protocol ip prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
            tc filter add dev $IFACE parent 1: protocol ipv6 prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
            tc filter add dev $IFACE parent 1: protocol ip prio 2 u32 match ip tos 0xb8 0xfc flowid 1:1 2>/dev/null
            tc filter add dev $IFACE parent 1: protocol ip prio 3 u32 match ip protocol 6 0xff match u8 0x10 0xff at 33 flowid 1:1 2>/dev/null
            echo "FQCODEL $IFACE $LIMIT $TARGET"
        else
            echo "QDISCFAIL $IFACE"
        fi
    fi
fi
