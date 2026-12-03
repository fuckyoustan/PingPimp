# Boot-time cleanups only. Deliberately NOT touched anymore:
#  - the wpa_supplicant.conf ap_scan patch: device-specific supplicant state,
#    and an explicit ap_scan breaks hotspot association on some legacy ROMs.
#  - "ifconfig wlan0 -allmulti/-promisc": a persistent receive filter change.
#    When the hotspot later comes up on wlan0 itself, several drivers deliver
#    multicast of associated clients (mDNS, DHCPv6, NDP) only with allmulti on,
#    so flipping it off is exactly the "clients cannot connect" failure.
stop tcpdump 2>/dev/null
stop vendor.tcpdump 2>/dev/null
stop cnss_diag 2>/dev/null
stop vendor.cnss_diag 2>/dev/null
if [ -d /data/vendor/wlan_logs ]; then
    rm -rf /data/vendor/wlan_logs/*
    echo "WLANLOGS cleared"
fi
