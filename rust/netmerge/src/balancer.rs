//! Dial outbound flows through the scheduler, ported from the Go `balancer.go`.
//!
//! Every flow tries one network at a time and fails over on link-level errors, the
//! same way the Go engine does. A successful dial leaves the slot acquired; the
//! caller must release it (or hand it to a relay/flow guard).

use std::collections::HashSet;
use std::io;
use std::net::SocketAddr;
use std::sync::atomic::{AtomicU8, Ordering};
use std::sync::Arc;

use tokio::net::{TcpStream, UdpSocket};

use crate::outbound::{self, FAIL_COOLDOWN};
use crate::scheduler::{Scheduler, Slot, FAM4, FAM6};

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum V6Mode {
    Auto,
    On,
    Off,
}

impl V6Mode {
    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "auto" => Some(Self::Auto),
            "on" => Some(Self::On),
            "off" => Some(Self::Off),
            _ => None,
        }
    }
}

pub struct Balancer {
    pub sched: Arc<Scheduler>,
    v6: AtomicU8,
}

/// A dial can be dropped at any await point (pause, teardown, task abort).
/// Release its scheduler reservation unless ownership reaches the relay.
struct DialReservation<'a> {
    sched: &'a Scheduler,
    slot: Arc<Slot>,
    fam: usize,
    key: &'a str,
    held: bool,
}

impl Drop for DialReservation<'_> {
    fn drop(&mut self) {
        if self.held {
            self.sched.release_dest(&self.slot, self.fam, self.key);
        }
    }
}

impl Balancer {
    pub fn new(sched: Arc<Scheduler>) -> Self {
        Self {
            sched,
            v6: AtomicU8::new(0),
        }
    }

    pub fn set_v6_mode(&self, mode: V6Mode) {
        self.v6.store(mode as u8, Ordering::Release);
    }

    pub fn v6_mode(&self) -> V6Mode {
        match self.v6.load(Ordering::Acquire) {
            1 => V6Mode::On,
            2 => V6Mode::Off,
            _ => V6Mode::Auto,
        }
    }

    /// Consulted for every new IPv6 flow.
    pub fn v6_allowed(&self) -> bool {
        match self.v6_mode() {
            V6Mode::Off => false,
            V6Mode::On => self.sched.v6_usable(),
            V6Mode::Auto => self.sched.v6_covers_all(),
        }
    }

    /// Connects to `remote`, trying every usable network until one works. The
    /// returned slot is still acquired: release it with `release_dest`.
    pub async fn dial_tcp(
        &self,
        remote: SocketAddr,
        key: &str,
    ) -> io::Result<(TcpStream, Arc<Slot>, usize)> {
        let f = if remote.is_ipv6() { FAM6 } else { FAM4 };
        let mut tried: HashSet<String> = HashSet::new();
        let mut last_err: Option<io::Error> = None;
        loop {
            let Some(slot) = self.sched.acquire_dest(f, &tried, key) else {
                return Err(last_err.unwrap_or_else(|| {
                    io::Error::new(io::ErrorKind::AddrNotAvailable, "no usable network adapter")
                }));
            };
            tried.insert(slot.name.clone());
            let mut reservation = DialReservation {
                sched: &self.sched,
                slot: slot.clone(),
                fam: f,
                key,
                held: true,
            };
            match outbound::connect_tcp(slot.handle(), remote).await {
                Ok(stream) => {
                    reservation.held = false;
                    return Ok((stream, slot, f));
                }
                Err(err) => {
                    drop(reservation);
                    let c = outbound::classify(&err);
                    if c.link_down {
                        self.sched.fail(&slot, f, FAIL_COOLDOWN);
                    } else if c.retry {
                        self.sched.suspect(&slot, f);
                    }
                    let retry = c.retry;
                    last_err = Some(err);
                    if !retry {
                        return Err(last_err.unwrap());
                    }
                }
            }
        }
    }

    /// Opens a UDP socket pinned to one network. `key` empty means the socket is
    /// not a real flow: it releases its balancing slot immediately, like DNS in
    /// the Go engine. A non-empty key (QUIC on port 443) holds the slot until the
    /// caller releases it.
    pub async fn listen_udp(&self, f: usize, key: &str) -> io::Result<(UdpSocket, Arc<Slot>)> {
        let mut tried: HashSet<String> = HashSet::new();
        let mut last_err: Option<io::Error> = None;
        loop {
            let Some(slot) = self.sched.acquire_dest(f, &tried, key) else {
                return Err(last_err.unwrap_or_else(|| {
                    io::Error::new(io::ErrorKind::AddrNotAvailable, "no usable network adapter")
                }));
            };
            tried.insert(slot.name.clone());

            // Connected UDP needs a destination only at send time; binding the
            // Network handle is what pins egress. 0.0.0.0:0 works for both
            // families because the kernel picks the source from the Network.
            match outbound::bind_udp(slot.handle(), f).await {
                Ok(sock) => {
                    if key.is_empty() {
                        self.sched.release_for(&slot, f);
                    }
                    return Ok((sock, slot));
                }
                Err(err) => {
                    self.sched.release_dest(&slot, f, key);
                    if outbound::classify(&err).link_down {
                        self.sched.fail(&slot, f, FAIL_COOLDOWN);
                    }
                    last_err = Some(err);
                }
            }
        }
    }
}

/// Group key: the owning app when known, else the destination server.
pub fn group_key(group: i64, host: &str) -> String {
    if group >= 0 {
        format!("app:{group}")
    } else {
        format!("ip:{host}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    fn loopback_balancer() -> Balancer {
        let sched = Arc::new(Scheduler::new());
        sched.update(&[crate::scheduler::Nic {
            name: "loopback".to_string(),
            handle: 0,
            v4: true,
            v6: false,
            weight: 1.0,
        }]);
        Balancer::new(sched)
    }

    #[tokio::test]
    async fn cancelling_a_tcp_dial_releases_its_slot() {
        let bal = loopback_balancer();
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let mut dial = Box::pin(bal.dial_tcp(addr, "app:42"));
        assert!(futures::poll!(dial.as_mut()).is_pending());
        assert_eq!(bal.sched.snapshot()[0].active, 1);

        drop(dial);

        assert_eq!(bal.sched.snapshot()[0].active, 0);
    }

    #[tokio::test]
    async fn tcp_flows_reach_a_server_and_release_the_slot() {
        let bal = loopback_balancer();
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut conn, _) = listener.accept().await.unwrap();
            let mut buf = [0u8; 4];
            conn.read_exact(&mut buf).await.unwrap();
            conn.write_all(&buf).await.unwrap();
        });

        let (mut client, slot, fam) = bal.dial_tcp(addr, "ip:127.0.0.1").await.unwrap();
        assert_eq!(fam, FAM4);
        assert_eq!(slot.active.load(Ordering::Relaxed), 1);
        client.write_all(b"ping").await.unwrap();
        let mut buf = [0u8; 4];
        client.read_exact(&mut buf).await.unwrap();
        assert_eq!(&buf, b"ping");
        bal.sched.release_dest(&slot, fam, "ip:127.0.0.1");
        assert_eq!(slot.active.load(Ordering::Relaxed), 0);
        server.await.unwrap();
    }

    #[tokio::test]
    async fn udp_sockets_are_bound_and_send_datagrams() {
        let bal = loopback_balancer();
        let (socket, _slot) = bal.listen_udp(FAM4, "").await.unwrap();
        let server = tokio::net::UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let addr = server.local_addr().unwrap();

        socket.send_to(b"hello", addr).await.unwrap();
        let mut buf = [0u8; 16];
        let (n, from) = server.recv_from(&mut buf).await.unwrap();
        assert_eq!(&buf[..n], b"hello");
        server.send_to(b"world", from).await.unwrap();

        let (n, _) = socket.recv_from(&mut buf).await.unwrap();
        assert_eq!(&buf[..n], b"world");
    }
}
