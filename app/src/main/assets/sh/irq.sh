# $1 = pin (network IRQs on the performance cores) | restore (all online cores)
# The pin mask is derived from per-CPU hardware max frequencies, intersected
# with the online set, so 8-core (4+4), 6-core (4+2) and 1+3 layouts all land
# on the real big cores instead of a hardcoded guess.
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
            if ((getline v < f) > 0) { v += 0; if (v > maxf) maxf = v; freq[cpu] = v }
            close(f)
        }
        close(cmd)
        m = 0
        if (maxf == 0) {
            for (c in on) m += 2 ^ c
        } else {
            for (c in freq) if (freq[c] >= maxf && on[c]) m += 2 ^ c
            if (m == 0) for (c in on) m += 2 ^ c
        }
        printf "%x\n", m
    }'
}
if [ "$1" = "pin" ]; then M=$(big_mask); else M=$(all_mask); fi
failed=0
for irq in $(grep -iE 'wlan|rmnet|ccmni' /proc/interrupts | awk '{print $1}' | tr -d ':'); do
    echo "$M" > /proc/irq/$irq/smp_affinity 2>/dev/null || failed=1
done
echo "RESULT $failed $M"
