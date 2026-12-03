# Report-only: the global default qdisc is deliberately left untouched.
# Every interface created AFTER a change (the hotspot's AP interface above
# all) inherits the new default, and several Wi-Fi drivers mishandle
# association/DHCP of tethered clients under a non-kernel default qdisc.
# Shaping stays per-interface and explicit in tc.sh, which also skips live
# SoftAP interfaces.
if [ -e /proc/sys/net/core/default_qdisc ]; then
    cur=$(cat /proc/sys/net/core/default_qdisc 2>/dev/null)
    echo "QDISC ${cur:-unknown} UNCHANGED"
else
    echo "QDISC none"
fi
