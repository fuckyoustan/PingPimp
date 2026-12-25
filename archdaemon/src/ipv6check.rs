//! ipv6check: the diagnostic behind the "IPv6 Check" card on the Tweaks tab.
//! A Rust port of the user's check.sh, same four sections in the same order:
//!
//!   1. Kernel support   - /proc/net/if_inet6 exists and
//!                         /proc/sys/net/ipv6/conf/all/disable_ipv6 == 0
//!   2. Global addresses - /proc/net/if_inet6 rows with scope 0x00, the
//!                         kernel's own view of `ip -6 addr show scope global`
//!   3. Default gateway  - /proc/net/ipv6_route rows with dst ::/0 and a
//!                         non-zero next hop, i.e. `ip -6 route show default`
//!   4. Connectivity     - ICMPv6 echo to 2606:4700:4700::1111 (Cloudflare),
//!                         then 2001:4860:4860::8888 (Google): raw socket
//!                         first, the system ping6 / ping -6 binary as the
//!                         fallback when the kernel refuses raw sockets
//!
//! Output contract, one fact per line (parsed by Ipv6Check.kt):
//!
//!   KERNEL ok|disabled|missing
//!   ADDR <ip> <iface>            (zero or more lines)
//!   GW <ip>|none
//!   PING <avg_ms> <target>|none
//!
//! A missing kernel ends the report right there, exactly like the script's
//! `exit 1`: addresses, routes and pings cannot say anything beyond it.

use crate::icmp::parse_ping_output;
use crate::util::{path_exists, read_trim, run_quiet};
use std::net::Ipv6Addr;
use std::time::{Duration, Instant};

/// All-zero /0 destination, the `::/0` of a default route in /proc form.
const ZERO32: &str = "00000000000000000000000000000000";

/// The public servers check.sh probed, in its order.
const TARGETS: [(&str, &str); 2] = [
    ("2606:4700:4700::1111", "cloudflare"),
    ("2001:4860:4860::8888", "google"),
];

pub fn cmd_ipv6check() -> i32 {
    // 1. Kernel
    let kernel = kernel_status();
    println!("KERNEL {kernel}");
    if kernel == "missing" {
        println!("ADDR none");
        println!("GW none");
        println!("PING none");
        return 0;
    }

    // 2. Public addresses
    let addrs = global_addresses();
    if addrs.is_empty() {
        println!("ADDR none");
    } else {
        for (ip, iface) in &addrs {
            println!("ADDR {ip} {iface}");
        }
    }

    // 3. Default gateway
    match default_gateway() {
        Some(gw) => println!("GW {gw}"),
        None => println!("GW none"),
    }

    // 4. Reachability
    match ping_v6_targets() {
        Some((avg_ms, target)) => println!("PING {avg_ms} {target}"),
        None => println!("PING none"),
    }
    0
}

fn kernel_status() -> &'static str {
    if !path_exists("/proc/net/if_inet6") {
        return "missing";
    }
    match read_trim("/proc/sys/net/ipv6/conf/all/disable_ipv6").as_deref() {
        Some("0") => "ok",
        // Unreadable or non-zero: supported but switched off (the script's
        // PERINGATAN branch, including its missing-file behaviour).
        _ => "disabled",
    }
}

fn global_addresses() -> Vec<(String, String)> {
    parse_global_addresses(&read_trim("/proc/net/if_inet6").unwrap_or_default())
}

/// Rows of /proc/net/if_inet6 whose scope field is 0x00 (global). Link-local
/// (0x20) and host (0x10) rows are skipped, so the report lists exactly what
/// `ip -6 addr show scope global` would.
pub fn parse_global_addresses(text: &str) -> Vec<(String, String)> {
    text.lines()
        .filter_map(|line| {
            let f: Vec<&str> = line.split_whitespace().collect();
            if f.len() < 6 || f[3] != "00" {
                return None;
            }
            Some((format_v6(f[0])?, f[5].to_string()))
        })
        .collect()
}

fn default_gateway() -> Option<String> {
    parse_default_gateway(&read_trim("/proc/net/ipv6_route").unwrap_or_default())
}

/// First `::/0` route whose next hop is not `::` itself. /proc/net/ipv6_route
/// rows are `dst dst_len src src_len nexthop metric ref use flags dev`, with
/// every address as 32 hex characters.
pub fn parse_default_gateway(text: &str) -> Option<String> {
    for line in text.lines() {
        let f: Vec<&str> = line.split_whitespace().collect();
        if f.len() < 6 {
            continue;
        }
        if f[0] != ZERO32 || f[1] != "00" {
            continue; // not the default route
        }
        if f[4] == ZERO32 {
            continue; // default but on-link: no gateway to report
        }
        if let Some(gw) = format_v6(f[4]) {
            return Some(gw);
        }
    }
    None
}

/// "24010db8" style /proc hex (32 characters) to the RFC 5952 form the UI
/// shows, via the standard library's own parser and formatter.
pub fn format_v6(hex: &str) -> Option<String> {
    if hex.len() != 32 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let groups: Vec<&str> = (0..32).step_by(4).map(|i| &hex[i..i + 4]).collect();
    groups
        .join(":")
        .parse::<Ipv6Addr>()
        .ok()
        .map(|a| a.to_string())
}

// ---------------------------------------------------------------------------
// ICMPv6 echo, raw socket first
// ---------------------------------------------------------------------------

struct RawPing6 {
    fd: i32,
}

impl RawPing6 {
    /// None when raw sockets are unavailable (permissions, non-root...).
    fn open() -> Option<RawPing6> {
        // SAFETY: plain socket(2) with constant arguments.
        let fd = unsafe {
            libc::socket(
                libc::AF_INET6,
                libc::SOCK_RAW,
                libc::IPPROTO_ICMPV6 as libc::c_int,
            )
        };
        if fd < 0 {
            return None;
        }
        Some(RawPing6 { fd })
    }

    fn set_recv_timeout(&self, ms: u64) {
        let tv = libc::timeval {
            tv_sec: (ms / 1000) as libc::time_t,
            tv_usec: ((ms % 1000) * 1000) as libc::suseconds_t,
        };
        // SAFETY: timeval outlives the call.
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

    /// One echo exchange. The kernel computes and inserts the ICMPv6 checksum
    /// for IPPROTO_ICMPV6 raw sockets (RFC 3542), so the header ships zeroed;
    /// raw IPv6 receives start at the ICMPv6 header, no IPv6 header to skip.
    /// Replies of other processes or stale (id, seq) pairs are skipped until
    /// the timeout, exactly like the v4 wait loop in icmp.rs.
    fn probe(&self, addr: Ipv6Addr, seq: u16, started: Instant) -> Option<u64> {
        let id = (std::process::id() & 0xffff) as u16;
        let mut packet = vec![0u8; 8 + 48];
        packet[0] = 128; // ICMPv6 echo request
        packet[4] = (id >> 8) as u8;
        packet[5] = (id & 0xff) as u8;
        packet[6] = (seq >> 8) as u8;
        packet[7] = (seq & 0xff) as u8;
        let dst = libc::sockaddr_in6 {
            sin6_family: libc::AF_INET6 as libc::sa_family_t,
            sin6_port: 0,
            sin6_flowinfo: 0,
            sin6_addr: libc::in6_addr {
                s6_addr: addr.octets(),
            },
            sin6_scope_id: 0,
        };
        // SAFETY: dst and packet are valid for the duration of the call.
        let rc = unsafe {
            libc::sendto(
                self.fd,
                packet.as_ptr() as *const libc::c_void,
                packet.len(),
                0,
                &dst as *const _ as *const libc::sockaddr,
                std::mem::size_of::<libc::sockaddr_in6>() as libc::socklen_t,
            )
        };
        if rc < 0 {
            // No route / IPv6 off: the send itself refuses, no point waiting.
            return None;
        }
        let mut buf = [0u8; 2048];
        loop {
            // SAFETY: buffer is valid and large enough for any ICMPv6 packet.
            let n = unsafe {
                libc::recv(
                    self.fd,
                    buf.as_mut_ptr() as *mut libc::c_void,
                    buf.len(),
                    0,
                )
            };
            if n < 0 {
                return None; // timeout (SO_RCVTIMEO) or hard error
            }
            let n = n as usize;
            if n < 8 {
                continue; // not even an ICMPv6 header
            }
            if buf[0] != 129 {
                continue; // echo reply is type 129; keep waiting
            }
            let r_id = ((buf[4] as u16) << 8) | buf[5] as u16;
            let r_seq = ((buf[6] as u16) << 8) | buf[7] as u16;
            if r_id != id || r_seq != seq {
                continue;
            }
            return Some(started.elapsed().as_millis() as u64);
        }
    }
}

impl Drop for RawPing6 {
    fn drop(&mut self) {
        // SAFETY: close(2) on an owned fd.
        unsafe { libc::close(self.fd) };
    }
}

/// Three probes, three seconds each: the script's `ping6 -c 3 -W 3`.
/// Some(list) means the raw socket worked (empty = no reply); None means the
/// kernel refused raw sockets and the caller should try the binary.
fn ping_v6_raw(addr: Ipv6Addr) -> Option<Vec<u64>> {
    let fd = RawPing6::open()?;
    let mut times = Vec::new();
    for seq in 0..3u16 {
        fd.set_recv_timeout(3000);
        let started = Instant::now();
        if let Some(rtt) = fd.probe(addr, seq, started) {
            times.push(rtt);
        }
        std::thread::sleep(Duration::from_millis(600));
    }
    Some(times)
}

/// The system binaries the app relied on before: ping6 on older ROMs, the
/// merged `ping -6` on modern Android. Whichever answers first wins.
fn ping_v6_via_binary(addr: &str) -> Option<Vec<u64>> {
    let candidates: [(&str, Vec<&str>); 2] = [
        ("ping6", vec!["-c", "3", "-W", "3", addr]),
        ("ping", vec!["-6", "-c", "3", "-W", "3", addr]),
    ];
    for (cmd, args) in candidates {
        if let Some((code, out)) = run_quiet(cmd, &args) {
            if code == 0 || out.contains("time=") {
                let stats = parse_ping_output(&out, 3);
                if !stats.times_ms.is_empty() {
                    return Some(stats.times_ms);
                }
            }
        }
    }
    None
}

/// Cloudflare first, Google as the backup, check.sh's order. Returns the
/// average RTT of whichever target answered; the target name borrows from
/// the TARGETS const, hence 'static.
fn ping_v6_targets() -> Option<(u64, &'static str)> {
    for (literal, name) in TARGETS {
        let Some(addr) = literal.parse::<Ipv6Addr>().ok() else { continue };
        let times = ping_v6_raw(addr).or_else(|| ping_v6_via_binary(literal));
        if let Some(times) = times {
            if !times.is_empty() {
                let avg = times.iter().sum::<u64>() / times.len() as u64;
                return Some((avg, name));
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_public_address() {
        assert_eq!(
            format_v6("24010db8000000000000000000000001").as_deref(),
            Some("2401:db8::1")
        );
    }

    #[test]
    fn formats_link_local() {
        assert_eq!(
            format_v6("fe800000000000000000000000000001").as_deref(),
            Some("fe80::1")
        );
    }

    #[test]
    fn formats_loopback() {
        assert_eq!(
            format_v6("00000000000000000000000000000001").as_deref(),
            Some("::1")
        );
    }

    #[test]
    fn rejects_malformed_hex() {
        assert!(format_v6("").is_none());
        assert!(format_v6("24010db8").is_none());
        // 32 characters, but 'z' is not a hex digit.
        let mut bad = String::from("2401");
        bad.push_str(&"0".repeat(26));
        bad.push_str("zz");
        assert_eq!(bad.len(), 32);
        assert!(format_v6(&bad).is_none());
        // 33 characters: one nibble too many.
        let long = format!("{}{}", "2".repeat(8), "0".repeat(25));
        assert_eq!(long.len(), 33);
        assert!(format_v6(&long).is_none());
    }

    #[test]
    fn global_rows_only() {
        // Kernel rows: `addr ifindex prefix scope flags dev`.
        let text = "00000000000000000000000000000001 01 80 10 80 lo\n\
                    fe800000000000000000000000000001 02 0a 20 80 wlan0\n\
                    24010db8000000000000000000000001 02 40 00 00 wlan0\n";
        let rows = parse_global_addresses(text);
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].0, "2401:db8::1");
        assert_eq!(rows[0].1, "wlan0");
    }

    #[test]
    fn short_rows_skipped() {
        assert!(parse_global_addresses("garbage\n\n").is_empty());
    }

    #[test]
    fn default_gateway_found() {
        let text = "fe800000000000000000000000000000 0a fe800000000000000000000000000000 0a 00000000000000000000000000000000 00000100 00000000 00000000 00000002 wlan0\n\
                    00000000000000000000000000000000 00 00000000000000000000000000000000 00 fe800000000000000000000000000001 00000100 00000000 00000000 00200002 wlan0\n";
        assert_eq!(parse_default_gateway(text).as_deref(), Some("fe80::1"));
    }

    #[test]
    fn onlink_default_has_no_gateway() {
        let text = "00000000000000000000000000000000 00 00000000000000000000000000000000 00 00000000000000000000000000000000 00000100 00000000 00000000 00200002 wlan0\n";
        assert!(parse_default_gateway(text).is_none());
    }

    #[test]
    fn non_default_routes_ignored() {
        let text = "fe800000000000000000000000000000 0a fe800000000000000000000000000000 0a fe800000000000000000000000000001 00000100 00000000 00000000 00200002 wlan0\n";
        assert!(parse_default_gateway(text).is_none());
    }

    #[test]
    fn empty_route_table() {
        assert!(parse_default_gateway("").is_none());
        assert!(parse_default_addresses_guard());
    }

    /// Guards the shape of the parse pair the Kotlin side keys off: an empty
    /// ADDR list is "none", a GW/PING miss is absent, never an empty string.
    fn parse_default_addresses_guard() -> bool {
        parse_global_addresses("").is_empty() && parse_default_gateway("").is_none()
    }
}
