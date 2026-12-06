# $1 = activity (game|...), $2 = fq_codel limit, $3 = fq_codel flows
# Shapes the interface carrying the default route. Field 5 of "ip route get"
# is NOT the interface (it is the gateway/table/src), so parse the token
# after "dev" instead. A live SoftAP is never shaped: DHCP and association
# traffic of tethered clients must not pass through a shaper.
#
# txqueuelen is deliberately NOT written here anymore: adapt() owns it. The
# old 500/1000 here fought the 2000/3000 there and re-inflated the queue on
# every tick - bufferbloat by tug of war.
#
# Shaper chain: CAKE (diffserv4 nat / nat / plain) -> classless fq_codel at
# the root -> three-band prio tree with fq_codel leaves. Every graft uses
# `tc qdisc replace`, never add: the interface almost always carries a root
# qdisc already (vendor mq, kernel default), a handle-0 default can never
# be deleted ("Cannot delete qdisc with handle of zero"), and plain `add`
# then fails with EEXIST - the old del-then-add pair reported QDISCFAIL on
# exactly those devices. On failure every attempt records its stage plus the
# kernel's first refusal line; the merge at QDISCFAIL time emits one entry
# per distinct refusal with the stages that hit it joined ("cake|fq_codel|
# prio: RTNETLINK answers: ..."), mirroring the Rust binary's diag_summary,
# so the log shows the whole chain ran instead of just the first stage.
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
        LIMIT=256; FLOWS=512; INTERVAL=50ms; TARGET=5ms
    else
        LIMIT="$2"; FLOWS="$3"; INTERVAL=100ms; TARGET=5ms
    fi
    # One "<stage><TAB><first stderr line>" per failed attempt.
    ATTEMPTS=""
    try_tc() {
        STAGE="$1"; shift
        if ERR=$(tc qdisc "$@" 2>&1); then return 0; fi
        REASON=$(printf '%s\n' "$ERR" | awk 'NF { sub(/^[ \t]+/, ""); sub(/[ \t]+$/, ""); print; exit }')
        ATTEMPTS="$ATTEMPTS$STAGE	${REASON:-tc could not be executed}
"
        return 1
    }
    mark_filters() {
        tc filter add dev "$IFACE" parent 1: protocol ip prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
        tc filter add dev "$IFACE" parent 1: protocol ipv6 prio 1 handle 0x40000000/0x40000000 fw flowid 1:1 2>/dev/null
        tc filter add dev "$IFACE" parent 1: protocol ip prio 2 u32 match ip tos 0xb8 0xfc flowid 1:1 2>/dev/null
    }
    if try_tc cake/diffserv4+nat replace dev "$IFACE" root handle 1: cake diffserv4 nat || \
       try_tc cake/nat replace dev "$IFACE" root handle 1: cake nat || \
       try_tc cake replace dev "$IFACE" root handle 1: cake; then
        mark_filters
        echo "CAKE $IFACE"
    elif try_tc fq_codel replace dev "$IFACE" root handle 1: fq_codel quantum 1514 limit "$LIMIT" flows "$FLOWS" interval "$INTERVAL" target "$TARGET" noecn; then
        mark_filters
        echo "FQCODEL $IFACE"
    elif try_tc prio replace dev "$IFACE" root handle 1: prio bands 3 priomap 1 2 2 2 1 2 0 0 1 1 1 1 1 1 1 1 && \
         try_tc prio.leaf add dev "$IFACE" parent 1:1 handle 10: fq_codel quantum 1514 limit "$LIMIT" flows "$FLOWS" interval "$INTERVAL" target "$TARGET" noecn; then
        tc qdisc add dev "$IFACE" parent 1:2 handle 20: fq_codel quantum 1514 limit "$LIMIT" flows "$FLOWS" interval 100ms target 5ms noecn 2>/dev/null
        tc qdisc add dev "$IFACE" parent 1:3 handle 30: fq_codel quantum 1514 limit $((LIMIT * 4)) flows "$FLOWS" interval 100ms target 10ms noecn 2>/dev/null
        mark_filters
        tc filter add dev "$IFACE" parent 1: protocol ip prio 3 u32 match ip protocol 6 0xff match u8 0x10 0xff at 33 flowid 1:1 2>/dev/null
        echo "FQCODEL $IFACE"
    else
        if tc qdisc show dev "$IFACE" root 2>/dev/null | grep -q 'qdisc prio 1:'; then
            tc qdisc del dev "$IFACE" root 2>/dev/null
        fi
        REASONS=$(printf '%s' "$ATTEMPTS" | awk -F'\t' '
            # Stages that hit the same refusal share one entry; each stage
            # label occurs at most once per run, so no duplicate check is
            # needed on the join.
            { stage = $1; reason = $2
              hit = 0
              for (i = 1; i <= n; i++) {
                  if (r[i] == reason) { s[i] = s[i] "|" stage; hit = 1; break }
              }
              if (!hit) { n++; s[n] = stage; r[n] = reason } }
            END { line = ""
                  for (i = 1; i <= n; i++) line = line (line == "" ? "" : " | ") s[i] ": " r[i]
                  print line }')
        [ -n "$REASONS" ] || REASONS="tc could not be executed"
        echo "QDISCFAIL $IFACE ($REASONS)"
    fi
fi
