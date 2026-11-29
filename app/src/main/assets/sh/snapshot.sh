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
