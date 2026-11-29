NETD=$(getprop init.svc.netd)
IFACE=0
for n in /sys/class/net/wlan0 /sys/class/net/rmnet_data0 /sys/class/net/rmnet0 /sys/class/net/ccmni0; do
    [ -d "$n" ] && IFACE=1 && break
done
ROUTE=0
ip route get 1.1.1.1 2>/dev/null | grep -qE 'dev (wlan|rmnet|ccmni)' && ROUTE=1
echo "netd=$NETD iface=$IFACE route=$ROUTE"
