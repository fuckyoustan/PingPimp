# $1 = pin (network IRQs on the big cores) | restore (all online cores)
#
# "Big" = every core outside the slowest cluster (prime + big on a 1+3+4 SoC,
# the four big cores on 4+4). The old derivation picked only the single prime
# core with the highest max frequency - exactly the core the game's own
# critical thread runs on, so network IRQs and the game fought over one CPU.
# With a vendor irqbalance daemon running, our pins would be overwritten
# anyway: we detect it and leave affinity to it.
all_mask() {
    awk 'BEGIN {
        while ((getline line < "/sys/devices/system/cpu/online") > 0) {
            split(line, parts, ",")
            for (i in parts) {
                k = split(parts[i], r, "-")
                if (k == 2) { for (c = r[1]; c <= r[2]; c++) on[c] = 1 }
                else on[parts[i] + 0] = 1
            }
        }
        m = 0
        for (c in on) m += 2 ^ c
        printf "%x\n", m
    }'
}
big_mask() {
    awk 'BEGIN {
        while ((getline line < "/sys/devices/system/cpu/online") > 0) {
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
            # all cores strictly faster than the slowest cluster: 4+4 -> the
            # big half, 1+3+4 -> prime+big, uniform -> everything.
            for (c in freq) if (freq[c] > minf && on[c]) m += 2 ^ c
            if (m == 0) for (c in on) m += 2 ^ c
        }
        printf "%x\n", m
    }'
}
if [ "$1" = "pin" ]; then M=$(big_mask); else M=$(all_mask); fi
# Vendor irqbalance reassigns affinity on its own schedule - pinning would be
# a silent tug of war, so we report it and stay out of its way.
if pgrep -x irqbalance >/dev/null 2>&1; then
    echo "IRQBALANCE"
    echo "RESULT 0 0 $M"
    exit 0
fi
total=0
failed=0
# Cellular IRQs on Qualcomm (mhi/ipa) and MediaTek (ccmni) plus Wi-Fi and USB
# NICs - "rmnet|ccmni" alone missed half the data path on modern SoCs.
for irq in $(grep -iE 'wlan|wifi|rmnet|ccmni|mhi|ipa|modem|eth|ncm|rndis' /proc/interrupts | awk '{print $1}' | tr -d ':'); do
    total=$((total + 1))
    echo "$M" > /proc/irq/$irq/smp_affinity 2>/dev/null || failed=$((failed + 1))
done
# RESULT <failed> <total> <mask>: one rejected write no longer marks the whole
# pass FAILED - the caller sees exactly how many IRQs moved.
echo "RESULT $failed $total $M"
