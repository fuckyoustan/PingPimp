# RPS/XPS masks on every queue, then DSCP/MARK rules for the boosted apps.
# `restore` clears per-queue RPS/XPS steering (kernel default: no CPU mask).
# A live SoftAP / P2P-GO interface is skipped: steering its RX queues while
# clients associate breaks the hotspot's receive path on several drivers.
#
# The mask is big.LITTLE-aware: everything above the slowest cluster's max
# frequency. rmnet/ccmni queues skip RPS (Qualcomm's SHS flow steering already
# lives there and rps_cpus fights it); XPS on the TX side stays.
if [ "$1" = "restore" ]; then
    failed=0
    for IFACE in /sys/class/net/*; do
        for Q in "$IFACE"/queues/rx-*; do
            [ -d "$Q" ] || continue
            echo 0 > "$Q/rps_cpus" 2>/dev/null || failed=$((failed + 1))
            echo 0 > "$Q/rps_flow_cnt" 2>/dev/null || :
        done
        for Q in "$IFACE"/queues/tx-*; do
            [ -d "$Q" ] || continue
            echo 0 > "$Q/xps_cpus" 2>/dev/null || failed=$((failed + 1))
        done
    done
    echo 0 > /proc/sys/net/core/rps_sock_flow_entries 2>/dev/null || failed=$((failed + 1))
    echo "RESTORE_FAILED $failed"
    exit 0
fi
CPUS=$(cat /sys/devices/system/cpu/present 2>/dev/null | awk -F- '{ n = $2 - $1 + 1; if (n < 1) n = 1; print n }')
MASK=$(awk 'BEGIN {
    while ((getline line < "/sys/devices/system/cpu/present") > 0) {
        split(line, parts, ",")
        for (i in parts) {
            k = split(parts[i], r, "-")
            if (k == 2) { for (c = r[1]; c <= r[2]; c++) on[c] = 1 }
            else on[parts[i] + 0] = 1
        }
    }
    cmd = "ls -d /sys/devices/system/cpu/cpu[0-9]*"
    while ((cmd | getline path) > 0) {
        cpu = path; sub(/.*cpu/, "", cpu); cpu += 0
        f = path "/cpufreq/cpuinfo_max_freq"
        if ((getline v < f) > 0) { v += 0; if (minf == 0 || v < minf) minf = v; freq[cpu] = v }
        close(f)
    }
    close(cmd)
    m = 0
    if (minf == 0) {
        for (c in on) m += 2 ^ c
    } else {
        # everything strictly faster than the slowest cluster; uniform SoCs
        # (or unreadable freqs) fall back to all online cores.
        for (c in freq) if (freq[c] > minf && on[c]) m += 2 ^ c
        if (m == 0) for (c in on) m += 2 ^ c
    }
    printf "%x\n", m
}')
if [ -z "$MASK" ] || [ "$MASK" = "0" ]; then
    # Fallback when the topology could not be read: plain core count.
    # CPU total is last-first+1 - the old `cut -d"-" -f2` returned the last
    # index, so an 8-core SoC reported 7 and produced a 7-bit mask.
    case "$CPUS" in
        [0-9]*) if [ "$CPUS" -ge 8 ]; then MASK="ff"; elif [ "$CPUS" -ge 4 ]; then MASK="f"; elif [ "$CPUS" -ge 2 ]; then MASK="3"; else MASK="1"; fi ;;
        *) MASK="ff" ;;
    esac
fi
APS=""
if command -v iw >/dev/null 2>&1; then
    APS=$(iw dev 2>/dev/null | awk '
        $1 == "Interface" { n = $2 }
        $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") print n }
    ')
else
    # Without iw we cannot see the SoftAP interfaces: everything that could be
    # one (wlan*/ap*/swlan*/p2p*) is conservatively left alone instead of the
    # hotspot protection quietly dying.
    echo "NOIW"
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
if echo "32768" > /proc/sys/net/core/rps_sock_flow_entries 2>/dev/null; then echo "RPS ok"; else echo "RPS fail"; fi
for IFACE in /sys/class/net/*; do
    N="${IFACE##*/}"
    case "$N" in lo*|dummy*|ifb*) continue ;; esac
    skip_iface "$N" && continue
    DO_RPS=1
    case "$N" in rmnet*|ccmni*|v4-rmnet*) DO_RPS=0 ;; esac   # SHS owns the RX path
    for RX in "$IFACE"/queues/rx-*; do
        if [ -d "$RX" ] && [ "$DO_RPS" = "1" ]; then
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
