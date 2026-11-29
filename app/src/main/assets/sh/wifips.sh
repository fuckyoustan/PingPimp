# $1 = off (power save disabled, low jitter) | on (restored)
if ! command -v iw >/dev/null 2>&1; then
    echo "UNSUPPORTED"
else
    IF=$(ip route get 1.1.1.1 2>/dev/null | awk '{print $5}' | head -n1)
    case "$IF" in wlan*) ;; *) IF="wlan0" ;; esac
    if iw dev "$IF" set power_save "$1" >/dev/null 2>&1; then
        echo "OK $IF"
    else
        echo "REJECTED $IF"
    fi
fi
