CONF=""
for f in /data/misc/wifi/wpa_supplicant.conf /data/misc/wifi/*/wpa_supplicant.conf; do
    [ -f "$f" ] && CONF="$f" && break
done
if [ -n "$CONF" ]; then
# p2p_disabled=1 is deliberately NOT written anymore: on devices whose
# hotspot runs as a P2P Group Owner it breaks client connections entirely.
grep -q "ap_scan=1" "$CONF" || echo "ap_scan=1" >> "$CONF"
    echo "WPA patched $CONF"
else
    echo "WPA absent"
fi
stop tcpdump 2>/dev/null
stop vendor.tcpdump 2>/dev/null
stop cnss_diag 2>/dev/null
stop vendor.cnss_diag 2>/dev/null
if [ -d /data/vendor/wlan_logs ]; then
    rm -rf /data/vendor/wlan_logs/*
    echo "WLANLOGS cleared"
fi
ifconfig wlan0 -allmulti 2>/dev/null
ifconfig wlan0 -promisc 2>/dev/null
