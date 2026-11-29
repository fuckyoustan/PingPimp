# $1 = pin (network IRQs on the big cores) | restore (all cores)
CPU_COUNT=$(cat /sys/devices/system/cpu/present | cut -d'-' -f2)
if [ "$1" = "pin" ]; then
    if [ "$CPU_COUNT" -ge 7 ]; then M="c0"; elif [ "$CPU_COUNT" -ge 3 ]; then M="c"; else M="3"; fi
else
    M="ff"
fi
failed=0
for irq in $(grep -iE 'wlan|rmnet|ccmni' /proc/interrupts | awk '{print $1}' | tr -d ':'); do
    echo "$M" > /proc/irq/$irq/smp_affinity 2>/dev/null || failed=1
done
echo "RESULT $failed $M"
