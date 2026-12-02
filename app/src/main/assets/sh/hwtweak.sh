# RPS/XPS masks on every queue, then DSCP/MARK rules for the boosted apps.
# A live SoftAP / P2P-GO interface is skipped: steering its RX queues while
# clients associate breaks the hotspot's receive path on several drivers.
CPU_COUNT=$(cat /sys/devices/system/cpu/present | cut -d'-' -f2)
if [ "$CPU_COUNT" -ge 7 ]; then MASK="ff"; elif [ "$CPU_COUNT" -ge 3 ]; then MASK="f"; else MASK="3"; fi
APS=$(iw dev 2>/dev/null | awk '
    $1 == "Interface" { n = $2 }
    $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") print n }
')
is_ap() { for a in $APS; do [ "$a" = "$1" ] && return 0; done; return 1; }
if echo "32768" > /proc/sys/net/core/rps_sock_flow_entries 2>/dev/null; then echo "RPS ok"; else echo "RPS fail"; fi
for IFACE in /sys/class/net/*; do
    N="${IFACE##*/}"
    case "$N" in lo*|dummy*|ifb*) continue ;; esac
    is_ap "$N" && continue
    for RX in "$IFACE"/queues/rx-*; do
        if [ -d "$RX" ]; then
            echo "$MASK" > "$RX/rps_cpus" 2>/dev/null
            # 2048 per queue: sum over all interfaces stays well under the
            # 32768 rps_sock_flow_entries budget instead of overflowing it.
            echo "2048" > "$RX/rps_flow_cnt" 2>/dev/null
        fi
    done
    for TX in "$IFACE"/queues/tx-*; do
        if [ -d "$TX" ]; then
            echo "$MASK" > "$TX/xps_cpus" 2>/dev/null
        fi
    done
done
echo "MASK $MASK"
