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

            match outbound::connect_tcp(slot.handle(), remote).await {
                Ok(stream) => return Ok((stream, slot, f)),
                Err(err) => {
                    self.sched.release_dest(&slot, f, key);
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
