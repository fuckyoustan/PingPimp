# $1 = off (disable IPv6) | on (enable/restore), $2 = boot (sysctl only) | live (also rewrite APN and re-attach)
#
# Reversible by construction:
#  - The protocol of every APN row we rewrite is backed up once
#    (/data/local/tmp/pingpimp_apn_backup), and "on" restores those values
#    instead of blindly forcing IPV4V6 everywhere.
#  - IMS and emergency APNs are never rewritten (their own protocol stays), so
#    VoLTE and emergency registration survive on any carrier.
#  - An IPv6-only carrier (every data APN is IPV6) refuses the change: forcing
#    IPv4 there would switch mobile data off completely.
#  - lo keeps ::1 - loopback IPv6 stays functional.
# A live SoftAP is off limits for the live path: rewriting the carrier APN and
# cycling airplane mode under an active hotspot tears the hotspot down (and on
# several ROMs it does not come back by itself - clients then "cannot connect").
BK=/data/local/tmp/pingpimp_apn_backup
mode="$1"
scope="$2"

# --- SoftAP detection -------------------------------------------------------
APS_ACTIVE=0
if command -v iw >/dev/null 2>&1; then
    iw dev 2>/dev/null | awk '
        $1 == "type" && ($2 == "AP" || $2 == "AP_VLAN" || $2 == "P2P-GO") { found = 1 }
        END { exit !found }
    ' && APS_ACTIVE=1
fi

# --- IPv6-only carrier guard (both paths: sysctl alone would kill data too) --
if [ "$mode" = "off" ]; then
    V6ONLY=0
    content query --uri content://telephony/carriers --projection protocol,type 2>/dev/null | awk '
        /ims|emergency/ { next }
        /protocol=IPV6/ { v6 = 1; next }
        /protocol=(IP,|IPV4V6|PPP|NULL)/ { mixed = 1 }
        END { exit !(v6 && !mixed) }
    ' && V6ONLY=1
    if [ "$V6ONLY" = "1" ]; then
        echo "IPV6ONLY"
        exit 0
    fi
fi

# --- sysctl part ------------------------------------------------------------
# lo is deliberately left alone: disable_ipv6=1 on lo breaks ::1 sockets.
if [ "$mode" = "off" ]; then V=1; else V=0; fi
sysctl -w net.ipv6.conf.all.disable_ipv6=$V
sysctl -w net.ipv6.conf.default.disable_ipv6=$V
if [ "$V" = "0" ]; then
    # Heal devices where an earlier PingPimp build had disabled loopback IPv6.
    sysctl -w net.ipv6.conf.lo.disable_ipv6=0 2>/dev/null
fi

# --- APN + re-attach part (live path only, never under a live SoftAP) -------
if [ "$scope" = "boot" ] || [ "$APS_ACTIVE" = "1" ]; then
    [ "$APS_ACTIVE" = "1" ] && [ "$scope" != "boot" ] && echo "APACTIVE"
    exit 0
fi

if [ "$mode" = "off" ]; then
    # Snapshot the original protocols once, before the first rewrite.
    if [ ! -s "$BK" ]; then
        content query --uri content://telephony/carriers --projection _id,protocol,roaming_protocol 2>/dev/null | grep 'Row:' > "$BK" 2>/dev/null || : > "$BK"
    fi
    # Only data APNs: IMS (VoLTE) and emergency rows keep their own protocol.
    content update --uri content://telephony/carriers \
        --bind protocol:s:IP --bind roaming_protocol:s:IP \
        --where "type IS NOT NULL AND type NOT LIKE '%ims%' AND type NOT LIKE '%emergency%'" 2>/dev/null
else
    # Restore the backed-up protocols row by row (item URI update).
    if [ -s "$BK" ]; then
        while IFS= read -r row; do
            case "$row" in *_id=*) ;; *) continue ;; esac
            id=${row#*_id=}; id=${id%%,*}
            proto=${row#*protocol=}; proto=${proto%%,*}
            roam=${row#*roaming_protocol=}; roam=${roam%%,*}
            [ -n "$id" ] || continue
            args=""
            [ "$proto" != "NULL" ] && [ -n "$proto" ] && args="$args --bind protocol:s:$proto"
            [ "$roam" != "NULL" ] && [ -n "$roam" ] && args="$args --bind roaming_protocol:s:$roam"
            [ -n "$args" ] && content update --uri "content://telephony/carriers/$id" $args 2>/dev/null
        done < "$BK"
    fi
fi

# --- Re-attach: airplane cycle (Android 11+; older ROMs get a manual hint) --
if cmd connectivity airplane-mode enable 2>/dev/null; then
    sleep 1
    cmd connectivity airplane-mode disable 2>/dev/null
else
    echo "CYCLE_SKIPPED"
fi
