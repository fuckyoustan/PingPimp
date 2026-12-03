out=""
for d in /sys/class/net/wlan* /sys/class/net/rmnet* /sys/class/net/ccmni*; do
    [ -d "$d" ] || continue
    n=${d##*/}
    read s < "$d/operstate" 2>/dev/null
    if [ "$s" = "up" ]; then s="UP"; else s="DOWN"; fi
    out="$out ${n}:${s}"
done
echo "IF$out"
echo "ROUTE $(ip route show default 2>/dev/null | head -n1)"
v=""
for i in tun0 wg0 tailscale0; do
    [ -d "/sys/class/net/$i" ] && v="$v $i"
done
echo "VPN$v"
# Live SoftAP / hotspot / Wi-Fi Direct GO interfaces. The daemon uses this to
# keep every per-interface tweak off the tethering path and to relax settings
# that break hotspot clients (Private DNS, VPN capture).
aps=""
if command -v iw >/dev/null 2>&1; then
    aps=$(iw dev 2>/dev/null | awk '
        $1 == "Interface" { n = $2 }
        $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { if (n != "") printf "%s ", n }
    ')
fi
echo "AP${aps:+ $aps}"
