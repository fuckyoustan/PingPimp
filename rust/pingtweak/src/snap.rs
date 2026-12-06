//! snapshot.sh and settle.sh, natively: interface states, default route,
//! VPN presence and live SoftAP detection - all from /sys and /proc with a
//! single `iw dev` spawn, instead of the script's shell+awk+ip pipeline.

use crate::route;
use crate::tweaks::iw_interfaces;
use crate::util::{list_dir_names, path_exists, prop, read_trim};

/// One line per interface: `wlan0:UP rmnet_data0:DOWN` (empty when none).
fn interfaces_line() -> String {
    let mut out = String::new();
    let names = list_dir_names("/sys/class/net");
    for n in names {
        if !(n.starts_with("wlan")
            || n.starts_with("rmnet")
            || n.starts_with("ccmni"))
        {
            continue;
        }
        let up = read_trim(&format!("/sys/class/net/{n}/operstate"))
            .map(|s| s == "up")
            .unwrap_or(false);
        out.push(' ');
        out.push_str(&n);
        out.push(':');
        out.push_str(if up { "UP" } else { "DOWN" });
    }
    out
}

/// Live SoftAP / hotspot / Wi-Fi Direct GO interface names. With `iw` this is
/// the authoritative mode query; without it (many MTK ROMs ship no iw) the
/// conventional SoftAP interface names stand in, so the daemon can still keep
/// per-interface tweaks off the tethering path and relax Private DNS while a
/// hotspot is up. `p2p` names are excluded: several drivers keep a p2p device
/// interface around permanently, which would read as "hotspot always on".
fn ap_interfaces() -> Vec<String> {
    let iw = iw_interfaces();
    if iw.has_iw {
        iw.aps
    } else {
        list_dir_names("/sys/class/net")
            .into_iter()
            .filter(|n| {
                (n.starts_with("ap") && n[2..].chars().all(|c| c.is_ascii_digit()))
                    || (n.starts_with("swlan") && n[5..].chars().all(|c| c.is_ascii_digit()))
            })
            .collect()
    }
}

pub fn cmd_snapshot() -> i32 {
    println!("IF{}", interfaces_line());
    println!("ROUTE {}", route::route_line());
    let mut vpn = String::new();
    for i in ["tun0", "wg0", "tailscale0"] {
        if path_exists(&format!("/sys/class/net/{i}")) {
            vpn.push(' ');
            vpn.push_str(i);
        }
    }
    println!("VPN{vpn}");
    let aps = ap_interfaces();
    if aps.is_empty() {
        println!("AP");
    } else {
        println!("AP {}", aps.join(" "));
    }
    0
}

pub fn cmd_settle() -> i32 {
    let netd = prop("init.svc.netd");
    let iface = ["wlan0", "rmnet_data0", "rmnet0", "ccmni0"]
        .iter()
        .any(|n| path_exists(&format!("/sys/class/net/{n}")));
    // "dev (wlan|rmnet|ccmni)" on the default route: the kernel table shows
    // exactly the interfaces `ip route get` could pick.
    let route_up = route::read_default_route()
        .map(|r| {
            r.iface.starts_with("wlan")
                || r.iface.starts_with("rmnet")
                || r.iface.starts_with("ccmni")
        })
        .unwrap_or(false);
    println!(
        "netd={} iface={} route={}",
        if netd.is_empty() { "unknown" } else { &netd },
        if iface { 1 } else { 0 },
        if route_up { 1 } else { 0 }
    );
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn interfaces_line_shape() {
        // Only runs where /sys/class/net exists (device); on a host it is
        // empty, which must not panic either.
        let s = interfaces_line();
        assert!(s.starts_with(' ') || s.is_empty());
        for part in s.split(' ').filter(|p| !p.is_empty()) {
            assert!(part.contains(':'), "bad pair {part}");
        }
    }
}
