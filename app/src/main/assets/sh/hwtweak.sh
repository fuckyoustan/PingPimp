CPU_COUNT=$(cat /sys/devices/system/cpu/present | cut -d'-' -f2)
if [ "$CPU_COUNT" -ge 7 ]; then MASK="ff"; elif [ "$CPU_COUNT" -ge 3 ]; then MASK="f"; else MASK="3"; fi
if echo "32768" > /proc/sys/net/core/rps_sock_flow_entries 2>/dev/null; then echo "RPS ok"; else echo "RPS fail"; fi
for IFACE in /sys/class/net/*; do
    N="${IFACE##*/}"
    case "$N" in lo*|dummy*|ifb*) continue ;; esac
    for RX in "$IFACE"/queues/rx-*; do
        if [ -d "$RX" ]; then
            echo "$MASK" > "$RX/rps_cpus" 2>/dev/null
            echo "4096" > "$RX/rps_flow_cnt" 2>/dev/null
        fi
    done
    for TX in "$IFACE"/queues/tx-*; do
        if [ -d "$TX" ]; then
            echo "$MASK" > "$TX/xps_cpus" 2>/dev/null
        fi
    done
done
echo "MASK $MASK"
