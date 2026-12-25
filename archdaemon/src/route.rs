//! IPv4 default-route lookup.
//!
//! Order matters and is the whole point of this module:
//!
//! 1. A netlink `RTM_GETROUTE` fib lookup - the exact request `ip route get`
//!    makes. The kernel walks the routing *rules* of the calling process, and
//!    on Android those rules point at per-network tables (netd keeps the
//!    default route of the current network in its own table, NOT in `main`).
//! 2. `/proc/net/route` - the main table, which is where desktop Linux (and
//!    very old netd) keeps the default route. Zero syscalls, but blind to the
//!    rule-selected route, so it is only a fallback.
//! 3. An `ip route get` spawn - used only when the netlink transport itself
//!    failed (socket refused, reply never came), never when the kernel gave a
//!    definitive "no route / unreachable" answer.
//!
//! Before this chain existed the lookup read only /proc/net/route: on every
//! Android 9+ device that yields no default route, so `default_iface()`
//! returned "" while the phone was fully online - which broke the connection
//! card, Smart Auto app detection, traffic control re-application and
//! per-network DNS in one stroke.

use crate::util::{list_dir_names, read_trim, run_quiet};
use std::net::Ipv4Addr;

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

// ---------------------------------------------------------------------------
// netlink fib lookup (the `ip route get` request, in-process)
// ---------------------------------------------------------------------------

// Stable uapi numbers; kept local so this file is self-contained.
const NLMSG_ERROR: u16 = 2;
const NLMSG_DONE: u16 = 3;
const RTM_NEWROUTE: u16 = 24;
const RTM_GETROUTE: u16 = 26;
const NLM_F_REQUEST: u16 = 1;

const RTA_DST: u16 = 1;
const RTA_OIF: u16 = 4;
const RTA_GATEWAY: u16 = 5;
const RTA_PRIORITY: u16 = 6;

const PROBE_ADDR: [u8; 4] = [1, 1, 1, 1];

/// `RTM_GETROUTE` request for 1.1.1.1/32: nlmsghdr + rtmsg + RTA_DST.
/// Hand-packed little helper instead of repr(C) structs, so no alignment or
/// layout assumption can drift between architectures.
pub fn build_route_request(seq: u32) -> Vec<u8> {
    let mut m = vec![0u8; 36];
    m[0..4].copy_from_slice(&36u32.to_ne_bytes()); // nlmsg_len
    m[4..6].copy_from_slice(&RTM_GETROUTE.to_ne_bytes());
    m[6..8].copy_from_slice(&NLM_F_REQUEST.to_ne_bytes());
    m[8..12].copy_from_slice(&seq.to_ne_bytes());
    // m[12..16]: nlmsg_pid = 0 (kernel fills it in)
    m[16] = libc::AF_INET as u8; // rtm_family
    m[17] = 32; // rtm_dst_len: full /32 so the kernel resolves a real next hop
    // m[18..28]: src_len/tos/table/protocol/scope/type/flags all zero
    m[28..30].copy_from_slice(&8u16.to_ne_bytes()); // rta_len
    m[30..32].copy_from_slice(&RTA_DST.to_ne_bytes());
    m[32..36].copy_from_slice(&PROBE_ADDR);
    m
}

#[derive(Default, Debug, PartialEq)]
pub struct RouteReply {
    /// Interface index (RTA_OIF); 0/None = no usable output interface.
    pub oif: Option<u32>,
    pub gateway: Option<[u8; 4]>,
    pub priority: Option<u32>,
}

/// Parses one netlink datagram.
/// - `Ok(Some(reply))`: a RTM_NEWROUTE answer (check `oif` before using it).
/// - `Ok(None)`: the kernel answered definitively "no route" (NLMSG_ERROR,
///   bare ack, DONE) - the caller must NOT retry with other lookups.
/// - `Err(())`: the buffer is not a usable netlink reply.
pub fn parse_route_reply(buf: &[u8]) -> Result<Option<RouteReply>, ()> {
    let mut off = 0usize;
    while off + 16 <= buf.len() {
        let len = u32::from_ne_bytes([buf[off], buf[off + 1], buf[off + 2], buf[off + 3]]) as usize;
        if len < 16 || off + len > buf.len() {
            return Err(());
        }
        let kind = u16::from_ne_bytes([buf[off + 4], buf[off + 5]]);
        let body = &buf[off..off + len];
        match kind {
            NLMSG_ERROR | NLMSG_DONE => return Ok(None),
            RTM_NEWROUTE => {
                if body.len() < 28 {
                    return Err(());
                }
                // nlmsghdr is 16 bytes, rtmsg 12: attributes start at 28.
                let mut reply = RouteReply::default();
                let mut a = 28usize;
                while a + 4 <= body.len() {
                    let alen = u16::from_ne_bytes([body[a], body[a + 1]]) as usize;
                    let atype = u16::from_ne_bytes([body[a + 2], body[a + 3]]);
                    if alen < 4 || a + alen > body.len() {
                        break;
                    }
                    let payload = &body[a + 4..a + alen];
                    match (atype, payload.len()) {
                        (RTA_OIF, n) if n >= 4 => {
                            reply.oif =
                                Some(u32::from_ne_bytes([payload[0], payload[1], payload[2], payload[3]]));
                        }
                        (RTA_GATEWAY, n) if n >= 4 => {
                            reply.gateway = Some([payload[0], payload[1], payload[2], payload[3]]);
                        }
                        (RTA_PRIORITY, n) if n >= 4 => {
                            reply.priority =
                                Some(u32::from_ne_bytes([payload[0], payload[1], payload[2], payload[3]]));
                        }
                        _ => {}
                    }
                    a += (alen + 3) & !3; // RTA_ALIGN
                }
                return Ok(Some(reply));
            }
            _ => {}
        }
        off += (len + 3) & !3; // NLMSG_ALIGN
    }
    Err(())
}

struct NetlinkSock {
    fd: i32,
}

impl NetlinkSock {
    /// None when netlink sockets are unavailable (should not happen on Linux).
    fn open() -> Option<NetlinkSock> {
        // SAFETY: plain socket(2) with constant arguments.
        let fd = unsafe {
            libc::socket(
                libc::AF_NETLINK,
                libc::SOCK_RAW | libc::SOCK_CLOEXEC,
                libc::NETLINK_ROUTE,
            )
        };
        if fd < 0 {
            return None;
        }
        Some(NetlinkSock { fd })
    }

    fn set_recv_timeout(&self, ms: u64) {
        let tv = libc::timeval {
            tv_sec: (ms / 1000) as libc::time_t,
            tv_usec: ((ms % 1000) * 1000) as libc::suseconds_t,
        };
        // SAFETY: tv outlives the call.
        unsafe {
            libc::setsockopt(
                self.fd,
                libc::SOL_SOCKET,
                libc::SO_RCVTIMEO,
                &tv as *const _ as *const libc::c_void,
                std::mem::size_of::<libc::timeval>() as libc::socklen_t,
            );
        }
    }
}

impl Drop for NetlinkSock {
    fn drop(&mut self) {
        // SAFETY: close(2) on an owned fd.
        unsafe { libc::close(self.fd) };
    }
}

fn sockaddr_nl() -> libc::sockaddr_nl {
    // SAFETY: sockaddr_nl is a plain C struct of integers; the all-zero
    // address ("this kernel", auto-assigned pid, no groups) is exactly what
    // `ip` itself binds to.
    let mut a: libc::sockaddr_nl = unsafe { std::mem::zeroed() };
    a.nl_family = libc::AF_NETLINK as libc::sa_family_t;
    a
}

/// One request/reply exchange. `Err(())` = transport trouble (socket, send,
/// timeout, garbage reply) - the caller may fall back to other lookups.
/// `Ok(None)` = the kernel knows no route: online elsewhere is impossible.
fn netlink_default_route() -> Result<Option<DefaultRoute>, ()> {
    let sk = NetlinkSock::open().ok_or(())?;
    sk.set_recv_timeout(300);
    let local = sockaddr_nl();
    // SAFETY: sockaddr_nl outlives the call.
    let bound = unsafe {
        libc::bind(
            sk.fd,
            &local as *const _ as *const libc::sockaddr,
            std::mem::size_of::<libc::sockaddr_nl>() as libc::socklen_t,
        )
    };
    if bound < 0 {
        return Err(());
    }
    let request = build_route_request(1);
    let kernel = sockaddr_nl();
    // SAFETY: request and sockaddr_nl are valid for the duration of the call.
    let mut sent = -1;
    for _ in 0..3 {
        sent = unsafe {
            libc::sendto(
                sk.fd,
                request.as_ptr() as *const libc::c_void,
                request.len(),
                0,
                &kernel as *const _ as *const libc::sockaddr,
                std::mem::size_of::<libc::sockaddr_nl>() as libc::socklen_t,
            )
        };
        if sent >= 0 || std::io::Error::last_os_error().raw_os_error() != Some(libc::EINTR) {
            break;
        }
    }
    if sent < 0 {
        return Err(());
    }
    let mut buf = [0u8; 8192];
    // SAFETY: buffer is valid and large enough for any route reply.
    let mut n = -1;
    for _ in 0..3 {
        n = unsafe {
            libc::recv(
                sk.fd,
                buf.as_mut_ptr() as *mut libc::c_void,
                buf.len(),
                0,
            )
        };
        if n >= 0 || std::io::Error::last_os_error().raw_os_error() != Some(libc::EINTR) {
            break;
        }
    }
    if n <= 0 {
        return Err(()); // timeout: treat as transport failure, allow fallbacks
    }
    match parse_route_reply(&buf[..n as usize])? {
        None => Ok(None),
        Some(reply) => {
            // OIF 0 or missing: the kernel returned a blackhole/unreachable
            // entry - a definitive "no usable route", not a transport error.
            let oif = match reply.oif.filter(|i| *i != 0) {
                Some(o) => o,
                None => return Ok(None),
            };
            let iface = match iface_of_index(oif) {
                Some(n) => n,
                None => return Ok(None),
            };
            Ok(Some(DefaultRoute {
                iface,
                gateway: reply.gateway,
                metric: reply.priority.map(|m| m as u64).unwrap_or(0),
            }))
        }
    }
}

/// Interface name for an ifindex, straight from /sys (no RTM_GETLINK needed).
fn iface_of_index(idx: u32) -> Option<String> {
    for n in list_dir_names("/sys/class/net") {
        if read_trim(&format!("/sys/class/net/{n}/ifindex"))
            .and_then(|v| v.trim().parse::<u32>().ok())
            == Some(idx)
        {
            return Some(n);
        }
    }
    None
}

// ---------------------------------------------------------------------------
// `ip route get` spawn fallback
// ---------------------------------------------------------------------------

/// "1.1.1.1 via 192.168.43.1 dev wlan0 table 1023 src ... metric 600" ->
/// route. Pure so it can be unit-tested.
pub fn parse_route_get(text: &str) -> Option<DefaultRoute> {
    let toks: Vec<&str> = text.split_whitespace().collect();
    let dev = toks
        .iter()
        .position(|t| *t == "dev")
        .and_then(|i| toks.get(i + 1))
        .copied()?;
    if dev.is_empty() {
        return None;
    }
    let gateway = toks
        .iter()
        .position(|t| *t == "via")
        .and_then(|i| toks.get(i + 1))
        .and_then(|s| s.parse::<Ipv4Addr>().ok())
        .map(|g| g.octets());
    let metric = toks
        .iter()
        .position(|t| *t == "metric")
        .and_then(|i| toks.get(i + 1))
        .and_then(|s| s.parse::<u64>().ok())
        .unwrap_or(0);
    Some(DefaultRoute {
        iface: dev.to_string(),
        gateway,
        metric,
    })
}

fn ip_route_get_default() -> Option<DefaultRoute> {
    let out = run_quiet("ip", &["route", "get", "1.1.1.1"])
        .map(|(_, s)| s)
        .unwrap_or_default();
    parse_route_get(&out)
}

// ---------------------------------------------------------------------------
// The chain every caller uses
// ---------------------------------------------------------------------------

pub fn read_default_route() -> Option<DefaultRoute> {
    match netlink_default_route() {
        Ok(route) => route,
        Err(()) => ip_route_get_default().or_else(|| {
            parse_default_route(&read_trim("/proc/net/route").unwrap_or_default())
        }),
    }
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

    const SAMPLE: &str = "Iface\tDestination\tGateway \tFlags\tRefCnt\tUse\tMetric\tMask\t\tMTU\tWindow\tRTT\n\n\neth0\t00000000\t0100A8C0\t0003\t0\t0\t600\t00000000\t0\t0\t0\n\n\nwlan0\t00000000\t00000000\t0001\t0\t0\t700\t00000000\t0\t0\t0\n\n\nrmnet_data0\t00000000\t64006401\t0003\t0\t0\t50\t00000000\t0\t0\t0\n";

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
        let text = "Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\n\n\nwlan0\t00000000\t00000000\t0001\t0\t0\t700\t00000000\n";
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

    // --- netlink -----------------------------------------------------------

    fn push_attr(msg: &mut Vec<u8>, atype: u16, payload: &[u8]) {
        let alen = (4 + payload.len()) as u16;
        let mut at = vec![0u8; 4];
        at[0..2].copy_from_slice(&alen.to_ne_bytes());
        at[2..4].copy_from_slice(&atype.to_ne_bytes());
        at.extend_from_slice(payload);
        while at.len() % 4 != 0 {
            at.push(0);
        }
        msg.extend_from_slice(&at);
    }

    fn route_message(reply_attrs: Vec<(&u16, Vec<u8>)>) -> Vec<u8> {
        let mut m = vec![0u8; 28];
        m[4..6].copy_from_slice(&RTM_NEWROUTE.to_ne_bytes());
        m[16] = libc::AF_INET as u8;
        for (t, p) in reply_attrs {
            push_attr(&mut m, *t, &p);
        }
        let len = m.len() as u32;
        m[0..4].copy_from_slice(&len.to_ne_bytes());
        m
    }

    #[test]
    fn request_shape() {
        let req = build_route_request(7);
        assert_eq!(req.len(), 36);
        let len = u32::from_ne_bytes([req[0], req[1], req[2], req[3]]);
        assert_eq!(len as usize, req.len());
        let kind = u16::from_ne_bytes([req[4], req[5]]);
        assert_eq!(kind, RTM_GETROUTE);
        let flags = u16::from_ne_bytes([req[6], req[7]]);
        assert_eq!(flags, NLM_F_REQUEST);
        let seq = u32::from_ne_bytes([req[8], req[9], req[10], req[11]]);
        assert_eq!(seq, 7);
        assert_eq!(req[17], 32); // rtm_dst_len
        let rta_type = u16::from_ne_bytes([req[30], req[31]]);
        assert_eq!(rta_type, RTA_DST);
        assert_eq!(&req[32..36], &[1, 1, 1, 1]);
    }

    #[test]
    fn reply_with_oif_gateway_priority() {
        let m = route_message(vec![
            (&RTA_OIF, 2u32.to_ne_bytes().to_vec()),
            (&RTA_GATEWAY, vec![192, 168, 43, 1]),
            (&RTA_PRIORITY, 600u32.to_ne_bytes().to_vec()),
        ]);
        let r = parse_route_reply(&m).expect("usable").expect("route");
        assert_eq!(r.oif, Some(2));
        assert_eq!(r.gateway, Some([192, 168, 43, 1]));
        assert_eq!(r.priority, Some(600));
    }

    #[test]
    fn reply_skips_unknown_attrs() {
        // RTA_PREFSRC (7) sits between the ones we read: it must be skipped
        // cleanly thanks to the aligned advance.
        let m = route_message(vec![
            (&RTA_DST, vec![1, 1, 1, 1]),
            (&7, vec![10, 0, 0, 5]),
            (&RTA_OIF, 5u32.to_ne_bytes().to_vec()),
        ]);
        let r = parse_route_reply(&m).expect("usable").expect("route");
        assert_eq!(r.oif, Some(5));
        assert_eq!(r.gateway, None);
    }

    #[test]
    fn reply_error_is_definitive_none() {
        // NLMSG_ERROR with nonzero errno (e.g. ENETUNREACH): the kernel
        // answered, so no other lookup should retry.
        let mut m = vec![0u8; 20];
        let len = 20u32;
        m[0..4].copy_from_slice(&len.to_ne_bytes());
        m[4..6].copy_from_slice(&NLMSG_ERROR.to_ne_bytes());
        let errno: i32 = libc::ENETUNREACH;
        m[16..20].copy_from_slice(&errno.to_ne_bytes());
        assert_eq!(parse_route_reply(&m), Ok(None));
        // Bare ACK (code 0) is equally definitive.
        m[16..20].copy_from_slice(&0i32.to_ne_bytes());
        assert_eq!(parse_route_reply(&m), Ok(None));
    }

    #[test]
    fn reply_garbage_is_transport_error() {
        assert_eq!(parse_route_reply(&[]), Err(()));
        assert_eq!(parse_route_reply(&[0u8; 8]), Err(()));
        // nlmsg_len larger than the buffer: malformed.
        let mut m = vec![0u8; 20];
        m[0..4].copy_from_slice(&999u32.to_ne_bytes());
        m[4..6].copy_from_slice(&RTM_NEWROUTE.to_ne_bytes());
        assert_eq!(parse_route_reply(&m), Err(()));
    }

    // --- `ip route get` text parsing ---------------------------------------

    #[test]
    fn route_get_dev_token() {
        let text = "1.1.1.1 via 192.168.43.1 dev wlan0 table main src 192.168.43.123 uid 0";
        let r = parse_route_get(text).expect("route");
        assert_eq!(r.iface, "wlan0");
        assert_eq!(r.gateway, Some([192, 168, 43, 1]));
        assert_eq!(parse_route_get("1.1.1.1 dev rmnet_data0").map(|r| r.iface).as_deref(), Some("rmnet_data0"));
        assert_eq!(parse_route_get("x via 10.0.0.1 dev eth1 metric 50").map(|r| r.metric), Some(50));
        assert!(parse_route_get("").is_none());
        assert!(parse_route_get("network unreachable").is_none());
        // Field 5 is the gateway, not the interface.
        assert_eq!(parse_route_get("x via 10.0.0.1 dev eth1").map(|r| r.iface).as_deref(), Some("eth1"));
    }
}
