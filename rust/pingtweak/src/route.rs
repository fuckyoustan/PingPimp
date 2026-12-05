//! IPv4 default-route lookup straight from /proc/net/route: no `ip route`
//! spawn, no shell, one file read. The kernel table has the same
//! information `ip route show default` prints for the main table.

use crate::util::read_trim;

pub struct DefaultRoute {
    pub iface: String,
    /// None when the route is on-link ("dev" only, gateway 0.0.0.0).
    pub gateway: Option<[u8; 4]>,
    pub metric: u64,
}

/// "0100A8C0" (little-endian) -> 192.168.0.1.
fn hex_le_to_addr(s: &str) -> Option<[u8; 4]> {
    if s.len() != 8 {
        return None;
    }
    let bytes: Vec<Option<u8>> = (0..4)
        .map(|i| u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).ok())
        .collect();
    let b0 = bytes[0]?; // the kernel prints little-endian hex
    let b1 = bytes[1]?;
    let b2 = bytes[2]?;
    let b3 = bytes[3]?;
    Some([b3, b2, b1, b0])
}

/// Best default route (destination 0.0.0.0, lowest metric) of a
/// /proc/net/route dump. Pure so it can be unit-tested.
pub fn parse_default_route(text: &str) -> Option<DefaultRoute> {
    let mut best: Option<DefaultRoute> = None;
    for line in text.lines().skip(1) {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() < 8 {
            continue;
        }
        let iface = cols[0];
        let dest = hex_le_to_addr(cols[1]).filter(|a| *a == [0, 0, 0, 0]);
        if dest.is_none() {
            continue;
        }
        let Ok(flags) = u32::from_str_radix(cols[3], 16) else { continue };
        if flags & 0x1 == 0 {
            continue; // RTF_UP
        }
        // Columns: Iface Destination Gateway Flags RefCnt Use Metric ...
        let Ok(metric) = cols[6].parse::<u64>() else { continue };
        let gateway = hex_le_to_addr(cols[2]).filter(|a| *a != [0, 0, 0, 0]);
        if best.as_ref().map(|b| metric < b.metric).unwrap_or(true) {
            best = Some(DefaultRoute {
                iface: iface.to_string(),
                gateway,
                metric,
            });
        }
    }
    best
}

pub fn read_default_route() -> Option<DefaultRoute> {
    parse_default_route(&read_trim("/proc/net/route").unwrap_or_default())
}

/// Same information `ip route show default | head -n1` gave: a stable string
/// that changes whenever the uplink moves.
pub fn route_line() -> String {
    match read_default_route() {
        Some(r) => match r.gateway {
            Some(g) => format!(
                "default via {}.{}.{}.{} dev {} metric {}",
                g[0], g[1], g[2], g[3], r.iface, r.metric
            ),
            None => format!("default dev {} metric {}", r.iface, r.metric),
        },
        None => String::new(),
    }
}

/// Interface carrying the default route, or "" when offline.
pub fn default_iface() -> String {
    read_default_route().map(|r| r.iface).unwrap_or_default()
}

/// Gateway of the default route as a printable address ("direct" on-link).
pub fn default_gw() -> String {
    read_default_route()
        .and_then(|r| r.gateway)
        .map(|g| format!("{}.{}.{}.{}", g[0], g[1], g[2], g[3]))
        .unwrap_or_else(|| "direct".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    const SAMPLE: &str = "Iface\tDestination\tGateway \tFlags\tRefCnt\tUse\tMetric\tMask\t\tMTU\tWindow\tRTT\n\neth0\t00000000\t0100A8C0\t0003\t0\t0\t600\t00000000\t0\t0\t0\n\nwlan0\t00000000\t00000000\t0001\t0\t0\t700\t00000000\t0\t0\t0\n\nrmnet_data0\t00000000\t64006401\t0003\t0\t0\t50\t00000000\t0\t0\t0\n";

    #[test]
    fn picks_lowest_metric() {
        let r = parse_default_route(SAMPLE).expect("route");
        assert_eq!(r.iface, "rmnet_data0");
        assert_eq!(r.gateway, Some([1, 100, 0, 100])); // "64006401", little-endian
        assert_eq!(r.metric, 50);
    }

    #[test]
    fn no_default_means_none() {
        let text = "Iface\tDestination\nlo\t7F000000\t00000000\t0001\t0\t0\t0\tFF000000\t0\t0\t0\n";
        assert!(parse_default_route(text).is_none());
        assert!(parse_default_route("").is_none());
    }

    #[test]
    fn on_link_gateway_is_none() {
        // Only the wlan0 line is a default route here.
        let text = "Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\n\nwlan0\t00000000\t00000000\t0001\t0\t0\t700\t00000000\n";
        let r = parse_default_route(text).expect("route");
        assert_eq!(r.gateway, None);
        assert_eq!(default_gw_style(r), "direct");
    }

    fn default_gw_style(r: DefaultRoute) -> String {
        match r.gateway {
            Some(g) => format!("{}.{}.{}.{}", g[0], g[1], g[2], g[3]),
            None => "direct".to_string(),
        }
    }
}
