//! Outbound sockets pinned to an Android network handle.
//!
//! `android_setsocknetwork` is the NDK form of `Network#bindSocket`; the app is
//! excluded from its own VPN, so these sockets leave straight through Wi-Fi or
//! cellular.

use std::io;
use std::net::SocketAddr;
use std::os::fd::AsRawFd;
use std::os::unix::io::RawFd;
use std::time::Duration;
use tokio::net::{TcpSocket, TcpStream, UdpSocket};

use socket2::{Domain, Protocol, Socket, Type};

pub const CONNECT_TIMEOUT: Duration = Duration::from_secs(8);
pub const PROBE_TIMEOUT: Duration = Duration::from_secs(2);
pub const FAIL_COOLDOWN: Duration = Duration::from_secs(15);

/// While a VPN is the default network, Android applies its small TCP buffer
/// limit to every socket. An explicit SO_SNDBUF is limited by
/// net.core.wmem_max instead, which is much larger on typical devices.
const SEND_BUF: usize = 4 << 20;

#[cfg(target_os = "android")]
#[link(name = "android")]
extern "C" {
    fn android_setsocknetwork(net_handle: u64, fd: libc::c_int) -> libc::c_int;
}

#[cfg(target_os = "android")]
fn pin(handle: u64, fd: RawFd) -> io::Result<()> {
    let r = unsafe { android_setsocknetwork(handle, fd) };
    if r == 0 {
        Ok(())
    } else {
        Err(io::Error::last_os_error())
    }
}

#[cfg(not(target_os = "android"))]
fn pin(_handle: u64, _fd: RawFd) -> io::Result<()> {
    Ok(())
}

fn domain(remote: SocketAddr) -> Domain {
    if remote.is_ipv6() {
        Domain::IPV6
    } else {
        Domain::IPV4
    }
}

/// Connects a TCP socket pinned to `handle`. The pin must happen before
/// `connect`, which is why the socket is built by hand instead of using
/// `TcpStream::connect`.
pub async fn connect_tcp(handle: u64, remote: SocketAddr) -> io::Result<TcpStream> {
    let socket = Socket::new(domain(remote), Type::STREAM, Some(Protocol::TCP))?;
    socket.set_nonblocking(true)?;
    socket.set_nodelay(true)?;
    socket.set_keepalive(true)?;
    pin(handle, socket.as_raw_fd())?;
    // Set after pinning, like the Go engine: while a VPN is the default
    // network, Android applies its small TCP buffer limit to every socket.
    socket.set_send_buffer_size(SEND_BUF)?;

    let std_stream: std::net::TcpStream = socket.into();
    let tcp = TcpSocket::from_std_stream(std_stream);
    match tokio::time::timeout(CONNECT_TIMEOUT, tcp.connect(remote)).await {
        Ok(Ok(stream)) => Ok(stream),
        Ok(Err(e)) => Err(e),
        Err(_) => Err(io::Error::new(io::ErrorKind::TimedOut, "connect timeout")),
    }
}

/// Opens an unconnected UDP socket pinned to `handle`, bound to the wildcard
/// address of the requested family. The caller sends with `send_to`.
pub async fn bind_udp(handle: u64, f: usize) -> io::Result<UdpSocket> {
    let v6 = f == crate::scheduler::FAM6;
    let socket = Socket::new(
        if v6 { Domain::IPV6 } else { Domain::IPV4 },
        Type::DGRAM,
        Some(Protocol::UDP),
    )?;
    socket.set_nonblocking(true)?;
    if v6 {
        socket.bind(&SocketAddr::from((std::net::Ipv6Addr::UNSPECIFIED, 0)).into())?;
    } else {
        socket.bind(&SocketAddr::from((std::net::Ipv4Addr::UNSPECIFIED, 0)).into())?;
    }
    pin(handle, socket.as_raw_fd())?;

    let std_socket: std::net::UdpSocket = socket.into();
    UdpSocket::from_std(std_socket)
}

fn targets(f: usize) -> &'static [&'static str] {
    if f == crate::scheduler::FAM6 {
        &["[2606:4700:4700::1111]:443", "[2001:4860:4860::8888]:443"]
    } else {
        &["1.1.1.1:443", "8.8.8.8:443"]
    }
}

/// A TCP connect to a well-known anycast address, bound to the network.
pub async fn probe(handle: u64, f: usize) -> bool {
    for target in targets(f) {
        let Ok(addr) = target.parse::<SocketAddr>() else {
            continue;
        };
        let attempt = async {
            let socket = Socket::new(domain(addr), Type::STREAM, Some(Protocol::TCP))?;
            socket.set_nonblocking(true)?;
            pin(handle, socket.as_raw_fd())?;
            let std_stream: std::net::TcpStream = socket.into();
            let tcp = TcpSocket::from_std_stream(std_stream);
            match tokio::time::timeout(PROBE_TIMEOUT, tcp.connect(addr)).await {
                Ok(Ok(stream)) => Ok(stream),
                Ok(Err(e)) => Err(e),
                Err(_) => Err(io::Error::new(io::ErrorKind::TimedOut, "probe timeout")),
            }
        };
        if matches!(attempt.await, Ok(_)) {
            return true;
        }
    }
    false
}

#[derive(Clone, Copy)]
pub struct DialClass {
    pub retry: bool,
    pub link_down: bool,
}

pub fn classify(err: &io::Error) -> DialClass {
    use io::ErrorKind::*;
    let kind = err.kind();
    let raw = err.raw_os_error().unwrap_or(0);
    if matches!(kind, AddrNotAvailable | NetworkDown | NetworkUnreachable)
        || matches!(
            raw,
            libc::EADDRNOTAVAIL | libc::ENETDOWN | libc::ENETUNREACH
        )
    {
        return DialClass {
            retry: true,
            link_down: true,
        };
    }
    if matches!(kind, HostUnreachable | TimedOut) || raw == libc::ETIMEDOUT {
        return DialClass {
            retry: true,
            link_down: false,
        };
    }
    if kind == ConnectionRefused || raw == libc::ECONNREFUSED {
        return DialClass {
            retry: false,
            link_down: false,
        };
    }
    DialClass {
        retry: false,
        link_down: false,
    }
}
