# $1 = activity (game|...), $2 = fq_codel limit, $3 = fq_codel flows
IFACE=$(ip route get 1.1.1.1 2>/dev/null | awk '{print $5}' | head -n1)
if [ -z "$IFACE" ]; then
    echo "NOIFACE"
else
    ACT="$1"
    if [ "$ACT" = "game" ]; then
        LIMIT=64; FLOWS=128; INTERVAL=10ms; TARGET=1ms; TXQ=500
    else
        LIMIT="$2"; FLOWS="$3"; INTERVAL=100ms; TARGET=5ms; TXQ=1000
    fi
    tc qdisc del dev $IFACE root 2>/dev/null
    if tc qdisc add dev lo root cake >/dev/null 2>&1; then
        HAS_CAKE=1
        tc qdisc del dev lo root >/dev/null 2>&1
    else
        HAS_CAKE=0
    fi
    if [ "$HAS_CAKE" -eq 1 ]; then
        if [ "$ACT" = "game" ]; then
            tc qdisc add dev $IFACE root handle 1: cake besteffort nat diffserv4 bandwidth 50mbit raw 2>/dev/null || \
            tc qdisc add dev $IFACE root handle 1: cake besteffort nat 2>/dev/null
        else
            tc qdisc add dev $IFACE root handle 1: cake besteffort nat 2>/dev/null
        fi
        tc filter add dev $IFACE parent 1: protocol ip prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
        tc filter add dev $IFACE parent 1: protocol ipv6 prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
        tc filter add dev $IFACE parent 1: protocol ip prio 2 u32 match ip tos 0xb8 0xfc flowid 1:1 2>/dev/null
        echo "CAKE $IFACE"
    else
        tc qdisc add dev $IFACE root handle 1: prio bands 3 priomap 1 2 2 2 1 2 0 0 1 1 1 1 1 1 1 1 2>/dev/null
        tc qdisc add dev $IFACE parent 1:1 handle 10: fq_codel quantum 1514 limit $LIMIT flows $FLOWS interval $INTERVAL target $TARGET noecn 2>/dev/null
        tc qdisc add dev $IFACE parent 1:2 handle 20: fq_codel quantum 1514 limit $LIMIT flows $FLOWS interval 100ms target 5ms noecn 2>/dev/null
        tc qdisc add dev $IFACE parent 1:3 handle 30: fq_codel quantum 1514 limit $((LIMIT * 4)) flows $FLOWS interval 100ms target 10ms noecn 2>/dev/null
        tc filter add dev $IFACE parent 1: protocol ip prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
        tc filter add dev $IFACE parent 1: protocol ipv6 prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
        tc filter add dev $IFACE parent 1: protocol ip prio 2 u32 match ip tos 0xb8 0xfc flowid 1:1 2>/dev/null
        tc filter add dev $IFACE parent 1: protocol ip prio 3 u32 match ip protocol 6 0xff match u8 0x10 0xff at 33 flowid 1:1 2>/dev/null
        echo "FQCODEL $IFACE $LIMIT $TARGET"
    fi
    ifconfig "$IFACE" txqueuelen "$TXQ" 2>/dev/null
    ip link set "$IFACE" txqueuelen "$TXQ" 2>/dev/null
fi
