//! ICMP echo probes. Root can use a raw socket, which removes the `ping`
//! spawn and gives exact per-probe timing; when the kernel or SELinux
//! denies raw sockets the system `ping` binary is used instead, so the
//! probe degrades to exactly the old behaviour instead of failing.

use crate::util::run_quiet;
use std::net::{Ipv4Addr, ToSocketAddrs};
use std::time::{Duration, Instant};

pub struct PingStats {
    pub sent: u32,
    pub received: u32,
    /// RTT of every received reply, whole milliseconds.
    pub times_ms: Vec<u64>,
}

/// Classic Internet checksum (RFC 1071).
pub fn checksum(data: &[u8]) -> u16 {
    let mut sum: u32 = 0;
    let mut chunks = data.chunks_exact(2);
    for c in &mut chunks {
        sum += u16::from_be_bytes([c[0], c[1]]) as u32;
    }
    if let [b] = chunks.remainder() {
        sum += (*b as u32) << 8;
    }
    while sum >> 16 != 0 {
        sum = (sum & 0xffff) + (sum >> 16);
    }
    !sum as u16
}

enum Probe {
    Fits(u64),
    /// Kernel refused the send: definitively larger than the path MTU.
    TooBig,
    Lost,
}

struct RawPing {
    fd: i32,
}

impl RawPing {
    /// None when raw sockets are unavailable (permissions, non-root...).
    fn open(host: &str) -> Option<(RawPing, Ipv4Addr)> {
        let addr = resolve_v4(host)?;
        // SAFETY: plain socket(2) with constant arguments.
        let fd = unsafe {
            libc::socket(
                libc::AF_INET,
                libc::SOCK_RAW,
                libc::IPPROTO_ICMP as libc::c_int,
            )
        };
        if fd < 0 {
            return None;
        }
        Some((RawPing { fd }, addr))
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

    fn set_df(&self, on: bool) -> bool {
        let val: libc::c_int = if on {
            libc::IP_PMTUDISC_DO
        } else {
            libc::IP_PMTUDISC_DONT
        };
        // SAFETY: int option value, valid for the duration of the call.
        let rc = unsafe {
            libc::setsockopt(
                self.fd,
                libc::IPPROTO_IP,
                libc::IP_MTU_DISCOVER,
                &val as *const _ as *const libc::c_void,
                std::mem::size_of::<libc::c_int>() as libc::socklen_t,
            )
        };
        rc == 0
    }

    /// Builds and sends one echo request. Err(TooBig) = EMSGSIZE.
    fn send(&self, addr: Ipv4Addr, seq: u16, payload_len: usize) -> Probe {
        let id = (std::process::id() & 0xffff) as u16;
        let mut packet = vec![0u8; 8 + payload_len];
        packet[0] = 8; // echo request
        packet[4] = (id >> 8) as u8;
        packet[5] = (id & 0xff) as u8;
        packet[6] = (seq >> 8) as u8;
        packet[7] = (seq & 0xff) as u8;
        let sum = checksum(&packet);
        packet[2] = (sum >> 8) as u8;
        packet[3] = (sum & 0xff) as u8;

        let dst = libc::sockaddr_in {
            sin_family: libc::AF_INET as libc::sa_family_t,
            sin_port: 0,
            sin_addr: libc::in_addr {
                s_addr: u32::from_ne_bytes(addr.octets()),
            },
            sin_zero: [0; 8],
        };
        // SAFETY: dst and packet are valid for the duration of the call.
        let rc = unsafe {
            libc::sendto(
                self.fd,
                packet.as_ptr() as *const libc::c_void,
                packet.len(),
                0,
                &dst as *const _ as *const libc::sockaddr,
                std::mem::size_of::<libc::sockaddr_in>() as libc::socklen_t,
            )
        };
        if rc >= 0 {
            return Probe::Fits(0); // RTT is filled by wait_reply below
        }
        // errno right after the failed send: raw_os_error() is the portable
        // std way (bionic does not export __errno_location via the libc crate).
        if std::io::Error::last_os_error().raw_os_error() == Some(libc::EMSGSIZE) {
            Probe::TooBig
        } else {
            Probe::Lost
        }
    }

    /// Waits for the echo reply of (id, seq); returns its RTT in ms.
    /// Stale/duplicate/error packets are skipped until the timeout.
    fn wait_reply(&self, seq: u16, started: Instant) -> Option<u64> {
        let id = (std::process::id() & 0xffff) as u16;
        let mut buf = [0u8; 2048];
        loop {
            // SAFETY: buffer is valid and large enough for any ICMP error.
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
            if n < 28 {
                continue; // not even IP+ICMP header
            }
            let ihl = ((buf[0] & 0x0f) as usize) * 4;
            if n < ihl + 8 {
                continue;
            }
            let icmp = &buf[ihl..];
            if icmp[0] != 0 {
                continue; // error/duplicate type: keep waiting
            }
            let r_id = ((icmp[4] as u16) << 8) | icmp[5] as u16;
            let r_seq = ((icmp[6] as u16) << 8) | icmp[7] as u16;
            if r_id != id || r_seq != seq {
                continue;
            }
            return Some(started.elapsed().as_millis() as u64);
        }
    }

    /// One full exchange: send + timed wait.
    fn probe(&self, addr: Ipv4Addr, seq: u16, payload_len: usize) -> Probe {
        match self.send(addr, seq, payload_len) {
            Probe::TooBig => Probe::TooBig,
            Probe::Lost => Probe::Lost,
            Probe::Fits(_) => {
                let started = Instant::now();
                match self.wait_reply(seq, started) {
                    Some(rtt) => Probe::Fits(rtt),
                    None => Probe::Lost,
                }
            }
        }
    }
}

impl Drop for RawPing {
    fn drop(&mut self) {
        // SAFETY: close(2) on an owned fd.
        unsafe { libc::close(self.fd) };
    }
}

fn resolve_v4(host: &str) -> Option<Ipv4Addr> {
    let host = if host.contains(':') {
        host.to_string()
    } else {
        format!("{host}:0")
    };
    for a in host.to_socket_addrs().ok()? {
        if let std::net::SocketAddr::V4(v4) = a {
            return Some(*v4.ip());
        }
    }
    None
}

/// Sends `count` echoes with `timeout_ms` per probe. None only when raw
/// sockets are unavailable and the caller should fall back to `ping`.
pub fn ping(host: &str, count: u32, timeout_ms: u64, interval_ms: u64) -> Option<PingStats> {
    let (fd, addr) = RawPing::open(host)?;
    let mut stats = PingStats {
        sent: 0,
        received: 0,
        times_ms: Vec::new(),
    };
    for i in 0..count {
        let seq = i as u16;
        fd.set_recv_timeout(timeout_ms);
        stats.sent += 1;
        // 56-byte ICMP packets: same size the `ping` default used.
        if let Probe::Fits(rtt) = fd.probe(addr, seq, 48) {
            stats.received += 1;
            stats.times_ms.push(rtt);
        }
        if i + 1 < count {
            std::thread::sleep(Duration::from_millis(interval_ms));
        }
    }
    Some(stats)
}

/// DF-probe of one payload size. None when raw sockets are unavailable.
/// Some(true) = fits; Some(false) = too large or lost (retried once, like
/// the shell-era dfPingFits).
pub fn df_fits(host: &str, size: usize) -> Option<bool> {
    let (fd, addr) = RawPing::open(host)?;
    if !fd.set_df(true) {
        return None;
    }
    fd.set_recv_timeout(1000);
    for seq in [1u16, 2u16] {
        match fd.probe(addr, seq, size) {
            Probe::TooBig => return Some(false), // kernel's verdict: too big
            Probe::Fits(_) => return Some(true),
            Probe::Lost => continue, // one retry for a lone lost packet
        }
    }
    Some(false)
}

// ---------------------------------------------------------------------------
// System `ping` binary fallback (the exact commands the app used before)
// ---------------------------------------------------------------------------

pub fn ping_via_binary(host: &str, count: u32, wait_secs: u32) -> PingStats {
    let out = run_quiet(
        "ping",
        &["-c", &count.to_string(), "-W", &wait_secs.to_string(), host],
    )
    .map(|(_, s)| s)
    .unwrap_or_default();
    parse_ping_output(&out, count)
}

pub fn df_fits_via_binary(host: &str, size: usize) -> bool {
    let (code, _) = run_quiet(
        "ping",
        &[
            "-M",
            "do",
            "-c",
            "1",
            "-W",
            "1",
            "-s",
            &size.to_string(),
            host,
        ],
    )
    .unwrap_or((-1, String::new()));
    code == 0
}

/// "(N)% packet loss" + "time=X.X" lines -> PingStats. Pure for tests.
pub fn parse_ping_output(out: &str, sent: u32) -> PingStats {
    let mut times: Vec<u64> = Vec::new();
    for line in out.lines() {
        if let Some(idx) = line.find("time=") {
            let rest = &line[idx + 5..];
            let num: String = rest
                .chars()
                .take_while(|c| c.is_ascii_digit() || *c == '.')
                .collect();
            let whole = num.split('.').next().unwrap_or("");
            if let Ok(t) = whole.parse::<u64>() {
                times.push(t);
            }
        }
    }
    let received = times.len() as u32;
    PingStats {
        sent,
        received,
        times_ms: times,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checksum_known_vector() {
        // RFC 1071 worked example: sum folds to 0xddf2, checksum 0x220d.
        let data = [0x00u8, 0x01, 0xf2, 0x03, 0xf4, 0xf5, 0xf6, 0xf7];
        assert_eq!(checksum(&data), 0x220d);
    }

    #[test]
    fn checksum_complement() {
        assert_eq!(checksum(&[0xff, 0xff]), 0);
        assert_eq!(checksum(&[0x01, 0x02, 0x03]), checksum(&[0x01, 0x02, 0x03]));
    }

    #[test]
    fn parses_ping_output() {
        let out = "PING 1.1.1.1: 56 data bytes\n64 bytes from 1.1.1.1: seq=0 ttl=57 time=23.4 ms\n64 bytes from 1.1.1.1: seq=1 ttl=57 time=31.9 ms\n--- 1.1.1.1 ping statistics ---\n2 packets transmitted, 2 packets received, 0% packet loss\n";
        let s = parse_ping_output(out, 2);
        assert_eq!(s.received, 2);
        assert_eq!(s.times_ms, vec![23, 31]);
    }

    #[test]
    fn ping_loss_only() {
        let out = "2 packets transmitted, 0 received, 100% packet loss";
        let s = parse_ping_output(out, 2);
        assert_eq!(s.received, 0);
        assert!(s.times_ms.is_empty());
    }
}
