//! The TUN data path: a smoltcp netstack terminates the VPN, and every accepted
//! TCP stream or UDP session is re-dialled through the scheduler.

use std::collections::HashMap;
use std::io;
use std::net::SocketAddr;
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd, RawFd};
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;

use etherparse::{
    icmpv6::DestUnreachableCode, Icmpv6Type, NetSlice, PacketBuilder, SlicedPacket, TcpHeader,
    TransportSlice,
};
use futures::stream::SplitSink;
use futures::{SinkExt, StreamExt};
use netstack_smoltcp::udp::UdpMsg;
use netstack_smoltcp::{StackBuilder, TcpListener, TcpStream, UdpSocket};
use tokio::io::unix::AsyncFd;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::UdpSocket as TokioUdpSocket;
use tokio::sync::Mutex;
use tokio::task::JoinSet;
use tokio_util::sync::CancellationToken;
use tracing::{debug, trace};

use crate::balancer::{group_key, Balancer};
use crate::owner;
use crate::scheduler::{FlowActivity, Scheduler, Slot, FAM4, FAM6};

const UDP_IDLE: Duration = Duration::from_secs(30);

/// Ceilings per process. Every flow holds an upstream socket (fd) plus
/// buffers, and the traffic comes from every app on the device: without a cap
/// one app opening connections or spraying UDP source ports could exhaust the
/// fd limit and take the whole tunnel down for all apps. Over the cap, new
/// flows are refused and the app sees an ordinary failed connection.
const MAX_UDP_SESSIONS: usize = 2048;
const MAX_TCP_FLOWS: usize = 4096;
static TCP_FLOWS: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

/// Holds one TCP flow slot; released on drop whatever way the flow ends.
struct TcpSlot;

impl TcpSlot {
    fn acquire() -> Option<TcpSlot> {
        let prev = TCP_FLOWS.fetch_add(1, Ordering::AcqRel);
        if prev >= MAX_TCP_FLOWS {
            TCP_FLOWS.fetch_sub(1, Ordering::AcqRel);
            return None;
        }
        Some(TcpSlot)
    }
}

impl Drop for TcpSlot {
    fn drop(&mut self) {
        TCP_FLOWS.fetch_sub(1, Ordering::AcqRel);
    }
}

/// Builds the netstack and spawns the data-path tasks. The descriptor is owned
/// from here on (the task closes it when the token is cancelled).
pub fn spawn(
    handle: &tokio::runtime::Handle,
    fd: RawFd,
    mtu: usize,
    bal: Arc<Balancer>,
    cancel: CancellationToken,
) -> io::Result<()> {
    let owned = unsafe { OwnedFd::from_raw_fd(fd) };
    set_nonblocking(&owned)?;
    // SAFETY: `owned` is the only owner of this detached TUN descriptor, and the
    // AsyncFd keeps it open for as long as the registration lives.
    //
    // The VPN service calls this on the Android main thread, which carries no
    // Tokio runtime context; `AsyncFd::register` resolves the reactor through
    // the calling thread's context and panics without one ("there is no
    // reactor running"), which aborts the whole app. block_on parks the caller
    // only for the microseconds the registration takes while the runtime's
    // workers drive the future, and the io::Result still reaches the caller.
    let tun = Arc::new(handle.block_on(async { unsafe { AsyncFd::register(owned) } })?);

    let (stack, runner, udp, tcp) = StackBuilder::default()
        .enable_tcp(true)
        .enable_udp(true)
        .enable_icmp(true)
        .mtu(mtu)
        .stack_buffer_size(512)
        .tcp_buffer_size(512)
        .udp_buffer_size(256)
        .build()?;

    handle.spawn(async move {
        if let Err(err) = run(tun, stack, runner, udp, tcp, bal, cancel).await {
            debug!("tunnel stopped: {err}");
        }
    });
    Ok(())
}

async fn run(
    tun: Arc<AsyncFd<OwnedFd>>,
    stack: netstack_smoltcp::Stack,
    runner: Option<netstack_smoltcp::Runner>,
    udp: Option<UdpSocket>,
    tcp: Option<TcpListener>,
    bal: Arc<Balancer>,
    cancel: CancellationToken,
) -> io::Result<()> {
    let mut tasks = JoinSet::new();
    if let Some(runner) = runner {
        tasks.spawn(async move {
            let _ = runner.await;
        });
    }

    let (sink, stream) = stack.split();
    let tun_read_task = tun.clone();
    let tun_write_task = tun.clone();
    let bal_read = bal.clone();
    let cancel_read = cancel.clone();
    tasks.spawn(async move {
        let _ = tun_read(tun_read_task, sink, bal_read, cancel_read).await;
    });
    tasks.spawn(async move {
        let _ = tun_write(tun_write_task, stream).await;
    });

    if let Some(listener) = tcp {
        tasks.spawn(accept_tcp(listener, bal.clone(), cancel.clone()));
    }
    if let Some(udp) = udp {
        tasks.spawn(udp_loop(udp, bal, cancel.clone()));
    }

    tokio::select! {
        _ = cancel.cancelled() => {}
        _ = tasks.join_next() => {
            // TUN EOF or a broken stack: tear the rest down too.
            cancel.cancel();
        }
    }
    tasks.abort_all();
    while tasks.join_next().await.is_some() {}
    Ok(())
}

fn set_nonblocking(fd: &OwnedFd) -> io::Result<()> {
    let raw = fd.as_raw_fd();
    let flags = unsafe { libc::fcntl(raw, libc::F_GETFL) };
    if flags < 0 {
        return Err(io::Error::last_os_error());
    }
    if unsafe { libc::fcntl(raw, libc::F_SETFL, flags | libc::O_NONBLOCK) } < 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

async fn read_packet(tun: &AsyncFd<OwnedFd>, buf: &mut [u8]) -> io::Result<usize> {
    loop {
        let mut ready = tun.readable().await?;
        match ready.try_io(|inner| {
            let fd = inner.get_ref().as_raw_fd();
            let n = unsafe { libc::read(fd, buf.as_mut_ptr() as *mut libc::c_void, buf.len()) };
            if n < 0 {
                Err(io::Error::last_os_error())
            } else {
                Ok(n as usize)
            }
        }) {
            Ok(Ok(n)) => return Ok(n),
            Ok(Err(err)) if err.kind() == io::ErrorKind::Interrupted => continue,
            Ok(Err(err)) => return Err(err),
            Err(_) => continue,
        }
    }
}

async fn write_packet(tun: &AsyncFd<OwnedFd>, packet: &[u8]) -> io::Result<()> {
    loop {
        let mut ready = tun.writable().await?;
        match ready.try_io(|inner| {
            let fd = inner.get_ref().as_raw_fd();
            let n =
                unsafe { libc::write(fd, packet.as_ptr() as *const libc::c_void, packet.len()) };
            if n < 0 {
                Err(io::Error::last_os_error())
            } else {
                Ok(n as usize)
            }
        }) {
            Ok(Ok(n)) if n == packet.len() => return Ok(()),
            Ok(Ok(_)) => return Err(io::Error::new(io::ErrorKind::WriteZero, "short TUN write")),
            Ok(Err(err)) if err.kind() == io::ErrorKind::Interrupted => continue,
            Ok(Err(err)) => return Err(err),
            Err(_) => continue,
        }
    }
}

async fn tun_read(
    tun: Arc<AsyncFd<OwnedFd>>,
    mut sink: SplitSink<netstack_smoltcp::Stack, Vec<u8>>,
    bal: Arc<Balancer>,
    cancel: CancellationToken,
) -> io::Result<()> {
    let mut buf = vec![0u8; 65536];
    loop {
        let n = tokio::select! {
            _ = cancel.cancelled() => return Ok(()),
            r = read_packet(&tun, &mut buf) => r?,
        };
        if n == 0 {
            return Ok(());
        }

        // IPv6 that cannot be balanced is refused at the SYN, so Happy
        // Eyeballs moves on to IPv4 immediately instead of after a timeout.
        if let Some(reply) = refuse_v6(&bal, &buf[..n]) {
            if !reply.is_empty() {
                write_packet(&tun, &reply).await?;
            }
            continue;
        }

        let frame = buf[..n].to_vec();
        tokio::select! {
            _ = cancel.cancelled() => return Ok(()),
            r = sink.send(frame) => {
                if r.is_err() {
                    return Ok(());
                }
            }
        }
    }
}

async fn tun_write(
    tun: Arc<AsyncFd<OwnedFd>>,
    mut stream: futures::stream::SplitStream<netstack_smoltcp::Stack>,
) -> io::Result<()> {
    while let Some(packet) = stream.next().await {
        let Ok(packet) = packet else { break };
        write_packet(&tun, &packet).await?;
    }
    Ok(())
}

/// Returns a packet to send straight back when IPv6 must not be used, or an
/// empty vector when the packet should just be dropped.
fn refuse_v6(bal: &Balancer, frame: &[u8]) -> Option<Vec<u8>> {
    // IPv4 is the common case; skip the full parse for it.
    if frame.first().map(|b| b >> 4) != Some(6) {
        return None;
    }
    let packet = SlicedPacket::from_ip(frame).ok()?;
    let (src, dst) = match packet.net.as_ref()? {
        NetSlice::Ipv6(v6) => (v6.header().source_addr(), v6.header().destination_addr()),
        _ => return None,
    };
    match packet.transport.as_ref() {
        Some(TransportSlice::Tcp(tcp)) => {
            // Established flows keep running even if IPv6 stops being usable;
            // only new connections are refused, so apps move to IPv4.
            if !tcp.syn() || tcp.ack() || bal.v6_allowed() {
                return None;
            }

            let mut header = TcpHeader::new(tcp.destination_port(), tcp.source_port(), 0, 0);
            header.rst = true;
            header.ack = true;
            header.acknowledgment_number = tcp.sequence_number().wrapping_add(1);
            let builder = PacketBuilder::ipv6(dst.octets(), src.octets(), 64).tcp_header(header);
            let mut out = Vec::with_capacity(builder.size(0));
            builder.write(&mut out, &[]).ok()?;
            Some(out)
        }
        Some(TransportSlice::Udp(_)) => {
            if bal.v6_allowed() {
                return None;
            }
            // ICMPv6 port unreachable makes QUIC and DNS fall back to IPv4
            // immediately instead of waiting for a timeout.
            let builder = PacketBuilder::ipv6(dst.octets(), src.octets(), 64).icmpv6(
                Icmpv6Type::DestinationUnreachable(DestUnreachableCode::Port),
            );
            let payload = &frame[..frame.len().min(1232)];
            let mut out = Vec::with_capacity(builder.size(payload.len()));
            builder.write(&mut out, payload).ok()?;
            Some(out)
        }
        _ => {
            if bal.v6_allowed() {
                None
            } else {
                Some(Vec::new())
            }
        }
    }
}

async fn accept_tcp(mut listener: TcpListener, bal: Arc<Balancer>, cancel: CancellationToken) {
    loop {
        let next = tokio::select! {
            _ = cancel.cancelled() => return,
            item = listener.next() => item,
        };
        let Some((stream, local, remote)) = next else {
            return;
        };
        if remote.is_ipv6() && !bal.v6_allowed() {
            drop(stream);
            continue;
        }
        let bal = bal.clone();
        let token = cancel.clone();
        tokio::spawn(async move {
            if let Err(err) = handle_tcp(stream, local, remote, bal, token).await {
                trace!("tcp flow ended: {err}");
            }
        });
    }
}

struct FlowGuard {
    sched: Arc<Scheduler>,
    slot: Arc<Slot>,
    fam: usize,
    key: String,
    activity: Arc<FlowActivity>,
}

impl Drop for FlowGuard {
    fn drop(&mut self) {
        self.slot.untrack(self.fam, &self.activity);
        self.sched.release_dest(&self.slot, self.fam, &self.key);
    }
}

async fn handle_tcp(
    stream: TcpStream,
    local: SocketAddr,
    remote: SocketAddr,
    bal: Arc<Balancer>,
    cancel: CancellationToken,
) -> io::Result<()> {
    let Some(_tcp_slot) = TcpSlot::acquire() else {
        return Err(io::Error::new(
            io::ErrorKind::ConnectionRefused,
            "too many concurrent TCP flows",
        ));
    };
    let fam = if remote.is_ipv6() { FAM6 } else { FAM4 };
    let host = remote.ip().to_string();
    let uid = owner::owner_uid(6, local, remote);
    let key = group_key(uid, &host);

    let (upstream, slot, _) = bal.dial_tcp(remote, &key).await?;
    let activity = slot.track_key(fam, &key);
    let slot_cancel = slot.flow_token();
    let _guard = FlowGuard {
        sched: bal.sched.clone(),
        slot: slot.clone(),
        fam,
        key: key.clone(),
        activity: activity.clone(),
    };

    let (mut client_rx, mut client_tx) = tokio::io::split(stream);
    let (mut server_rx, mut server_tx) = tokio::io::split(upstream);
    let abort = CancellationToken::new();

    let down = pump(
        &mut server_rx,
        &mut client_tx,
        &slot,
        fam,
        &activity,
        true,
        &abort,
    );
    let up = pump(
        &mut client_rx,
        &mut server_tx,
        &slot,
        fam,
        &activity,
        false,
        &abort,
    );

    let (down, up) = tokio::select! {
        _ = cancel.cancelled() => return Ok(()),
        _ = slot_cancel.cancelled() => return Ok(()),
        pair = async { tokio::join!(down, up) } => pair,
    };
    down.and(up)
}

#[allow(clippy::too_many_arguments)]
async fn pump<R, W>(
    reader: &mut R,
    writer: &mut W,
    slot: &Arc<Slot>,
    fam: usize,
    activity: &Arc<FlowActivity>,
    down: bool,
    abort: &CancellationToken,
) -> io::Result<()>
where
    R: AsyncRead + Unpin,
    W: AsyncWrite + Unpin,
{
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        let n = tokio::select! {
            _ = abort.cancelled() => {
                return Err(io::Error::new(io::ErrorKind::Interrupted, "flow aborted"))
            }
            r = reader.read(&mut buf) => r?,
        };
        if n == 0 {
            let _ = writer.shutdown().await;
            return Ok(());
        }

        activity.bytes.fetch_add(n as i64, Ordering::Relaxed);
        slot.add(fam, down, n);
        if down {
            slot.throttle(true, n).await;
        } else {
            slot.throttle(false, n).await;
        }
        if let Err(err) = writer.write_all(&buf[..n]).await {
            abort.cancel();
            return Err(err);
        }
    }
}

type SessionKey = (SocketAddr, SocketAddr);

struct UdpSession {
    socket: Arc<TokioUdpSocket>,
    slot: Arc<Slot>,
    sched: Arc<Scheduler>,
    fam: usize,
    key: String,
    activity: Option<Arc<FlowActivity>>,
    local: SocketAddr,
    remote: SocketAddr,
    slot_cancel: CancellationToken,
}

async fn udp_loop(udp: UdpSocket, bal: Arc<Balancer>, cancel: CancellationToken) {
    let (mut rx, tx) = udp.split();
    let writer = Arc::new(Mutex::new(tx));
    let sessions: Arc<Mutex<HashMap<SessionKey, Arc<UdpSession>>>> =
        Arc::new(Mutex::new(HashMap::new()));

    loop {
        let next = tokio::select! {
            _ = cancel.cancelled() => break,
            item = rx.next() => item,
        };
        let Some((payload, local, remote)) = next else {
            break;
        };
        if remote.is_ipv6() && !bal.v6_allowed() {
            continue;
        }

        let id = (local, remote);
        let existing = sessions.lock().await.get(&id).cloned();
        let session = match existing {
            Some(session) => session,
            None => {
                if sessions.lock().await.len() >= MAX_UDP_SESSIONS {
                    debug!("udp session table full; dropping new flow");
                    continue;
                }
                let fam = if remote.is_ipv6() { FAM6 } else { FAM4 };
                // UDP to 443 is QUIC: one socket can carry a whole download, so
                // it counts in the balancing like a TCP flow. Everything else
                // (DNS) just needs a spread-out pick and releases its slot.
                let group = if remote.port() == 443 {
                    owner::owner_uid(17, local, remote)
                } else {
                    -1
                };
                let dest = if remote.port() == 443 {
                    group_key(group, &remote.ip().to_string())
                } else {
                    String::new()
                };
                let (socket, slot) = match bal.listen_udp(fam, &dest).await {
                    Ok(pair) => pair,
                    Err(err) => {
                        debug!("udp dial failed: {err}");
                        continue;
                    }
                };
                let slot_cancel = slot.flow_token();
                let activity = if dest.is_empty() {
                    None
                } else {
                    Some(slot.track_key(fam, &dest))
                };
                let session = Arc::new(UdpSession {
                    socket: Arc::new(socket),
                    slot,
                    sched: bal.sched.clone(),
                    fam,
                    key: dest,
                    activity,
                    local,
                    remote,
                    slot_cancel,
                });
                sessions.lock().await.insert(id, session.clone());
                tokio::spawn(udp_recv(
                    session.clone(),
                    sessions.clone(),
                    writer.clone(),
                    cancel.clone(),
                ));
                session
            }
        };

        let n = payload.len();
        session.slot.add(session.fam, false, n);
        if let Some(activity) = &session.activity {
            activity.bytes.fetch_add(n as i64, Ordering::Relaxed);
        }
        session.slot.throttle_packet(false, n).await;
        if let Err(err) = session.socket.send_to(&payload, remote).await {
            trace!("udp send failed: {err}");
        }
    }
}

async fn udp_recv(
    session: Arc<UdpSession>,
    sessions: Arc<Mutex<HashMap<SessionKey, Arc<UdpSession>>>>,
    writer: Arc<Mutex<netstack_smoltcp::udp::WriteHalf>>,
    cancel: CancellationToken,
) {
    let mut buf = vec![0u8; 65536];
    loop {
        let result = tokio::select! {
            _ = cancel.cancelled() => break,
            _ = session.slot_cancel.cancelled() => break,
            r = tokio::time::timeout(UDP_IDLE, session.socket.recv_from(&mut buf)) => r,
        };
        let (n, from) = match result {
            Ok(Ok(value)) => value,
            _ => break,
        };
        if n == 0 {
            continue;
        }
        session.slot.add(session.fam, true, n);
        if let Some(activity) = &session.activity {
            activity.bytes.fetch_add(n as i64, Ordering::Relaxed);
        }
        session.slot.throttle_packet(true, n).await;
        let msg: UdpMsg = (buf[..n].to_vec(), session.local, from);
        if writer.lock().await.send(msg).await.is_err() {
            break;
        }
    }

    if let Some(activity) = &session.activity {
        session.slot.untrack(session.fam, activity);
    }
    if !session.key.is_empty() {
        session
            .sched
            .release_dest(&session.slot, session.fam, &session.key);
    }
    let mut map = sessions.lock().await;
    if let Some(current) = map.get(&(session.local, session.remote)) {
        if Arc::ptr_eq(current, &session) {
            map.remove(&(session.local, session.remote));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use etherparse::SlicedPacket;
    use futures::StreamExt;
    use std::net::{Ipv4Addr, SocketAddrV4};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    fn ipv4_tcp(src: SocketAddr, dst: SocketAddr, header: TcpHeader, payload: &[u8]) -> Vec<u8> {
        let (SocketAddr::V4(src), SocketAddr::V4(dst)) = (src, dst) else {
            panic!("IPv4 only")
        };
        let builder =
            PacketBuilder::ipv4(src.ip().octets(), dst.ip().octets(), 64).tcp_header(header);
        let mut out = Vec::with_capacity(builder.size(payload.len()));
        builder.write(&mut out, payload).unwrap();
        out
    }

    fn next_tcp(packet: &[u8]) -> (TcpHeader, Vec<u8>) {
        let sliced = SlicedPacket::from_ip(packet).unwrap();
        let Some(TransportSlice::Tcp(tcp)) = sliced.transport else {
            panic!("not TCP")
        };
        (tcp.to_header(), tcp.payload().to_vec())
    }

    /// Drives a TCP handshake through the real netstack and checks the addresses
    /// the listener reports, which are what the balancer dials and the owner
    /// resolver looks up.
    #[tokio::test]
    async fn tcp_handshake_reaches_the_listener_with_the_right_addresses() {
        let (stack, runner, _udp, tcp) = StackBuilder::default()
            .enable_tcp(true)
            .mtu(1500)
            .build()
            .unwrap();
        let mut listener = tcp.expect("listener");
        tokio::spawn(runner.expect("runner"));
        let (mut sink, mut stream) = stack.split();

        let client = SocketAddr::from(SocketAddrV4::new(Ipv4Addr::new(10, 0, 0, 2), 40000));
        let server = SocketAddr::from(SocketAddrV4::new(Ipv4Addr::new(192, 0, 2, 10), 80));
        let isn = 1000u32;

        let mut syn = TcpHeader::new(client.port(), server.port(), isn, 64240);
        syn.syn = true;
        sink.send(ipv4_tcp(client, server, syn, &[])).await.unwrap();

        let packet = tokio::time::timeout(Duration::from_secs(5), stream.next())
            .await
            .expect("SYN-ACK timeout")
            .expect("stack closed")
            .expect("stack error");
        let (syn_ack, _) = next_tcp(&packet);
        assert!(syn_ack.syn && syn_ack.ack);
        assert_eq!(syn_ack.acknowledgment_number, isn + 1);

        let mut ack = TcpHeader::new(client.port(), server.port(), isn + 1, 64240);
        ack.ack = true;
        ack.acknowledgment_number = syn_ack.sequence_number + 1;
        sink.send(ipv4_tcp(client, server, ack, &[])).await.unwrap();

        let (mut accepted, local, remote) =
            tokio::time::timeout(Duration::from_secs(5), listener.next())
                .await
                .expect("accept timeout")
                .expect("listener closed");
        assert_eq!(local, client, "local is the app side");
        assert_eq!(remote, server, "remote is the destination");

        let mut data = TcpHeader::new(client.port(), server.port(), isn + 1, 64240);
        data.ack = true;
        data.acknowledgment_number = syn_ack.sequence_number + 1;
        sink.send(ipv4_tcp(client, server, data, b"from app"))
            .await
            .unwrap();

        let mut buf = [0u8; 8];
        tokio::time::timeout(Duration::from_secs(5), accepted.read_exact(&mut buf))
            .await
            .expect("read timeout")
            .expect("read failed");
        assert_eq!(&buf, b"from app");

        accepted.write_all(b"to app").await.unwrap();
        let mut got = Vec::new();
        while got.is_empty() {
            let packet = tokio::time::timeout(Duration::from_secs(5), stream.next())
                .await
                .expect("reply timeout")
                .expect("stack closed")
                .expect("stack error");
            let (header, payload) = next_tcp(&packet);
            assert_eq!(header.destination_port, client.port());
            assert_eq!(header.source_port, server.port());
            got = payload;
        }
        assert_eq!(&got, b"to app");
    }

    /// `Java_netmerge_Native_start` runs on the Android main thread, which has
    /// no Tokio runtime context. Registering the TUN descriptor used to panic
    /// there ("there is no reactor running"), which — with panic=abort — took
    /// the whole app down the instant merging was switched on. This test calls
    /// `spawn` from exactly such a thread, so the regression can never come
    /// back silently.
    #[test]
    fn tunnel_spawns_from_a_thread_without_a_runtime() {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(1)
            .thread_name("netmerge-test")
            .enable_all()
            .build()
            .expect("runtime");
        let handle = rt.handle().clone();

        let bal = Arc::new(Balancer::new(Arc::new(Scheduler::new())));
        let cancel = CancellationToken::new();
        // A UDP socket stands in for the TUN: spawn only needs a valid,
        // non-blocking descriptor it can own and register.
        let sock = socket2::Socket::new(
            socket2::Domain::IPV4,
            socket2::Type::DGRAM,
            Some(socket2::Protocol::UDP),
        )
        .expect("socket");
        let fd = sock.as_raw_fd();
        // The tunnel takes ownership of the descriptor; forgetting the socket
        // avoids a double close.
        std::mem::forget(sock);

        let cancel_tunnel = cancel.clone();
        let worker = std::thread::spawn(move || {
            spawn(&handle, fd, 1280, bal, cancel_tunnel)
        });
        // A panic on the worker propagates through join with the original
        // message; before the fix that was "there is no reactor running".
        let spawned = worker.join().expect("spawn thread must not panic");
        assert!(spawned.is_ok(), "spawn must succeed outside a runtime: {spawned:?}");

        cancel.cancel();
        drop(rt);
    }
}

#[cfg(test)]
mod v6_tests {
    use super::*;
    use crate::balancer::V6Mode;
    use etherparse::{SlicedPacket, TcpHeader};
    use std::net::Ipv6Addr;
    use std::sync::Arc;

    fn refused_balancer() -> Balancer {
        let bal = Balancer::new(Arc::new(Scheduler::new()));
        bal.set_v6_mode(V6Mode::Off);
        bal
    }

    fn ipv6_tcp(src: Ipv6Addr, dst: Ipv6Addr, header: TcpHeader, payload: &[u8]) -> Vec<u8> {
        let builder = PacketBuilder::ipv6(src.octets(), dst.octets(), 64).tcp_header(header);
        let mut out = Vec::with_capacity(builder.size(payload.len()));
        builder.write(&mut out, payload).unwrap();
        out
    }

    #[test]
    fn refused_ipv6_syns_get_a_rst_so_happy_eyeballs_moves_on() {
        let bal = refused_balancer();
        let client = Ipv6Addr::new(0xfd6e, 0x6d65, 0x7267, 0, 0, 0, 0, 2);
        let server = Ipv6Addr::new(0x2606, 0x4700, 0, 0, 0, 0, 0, 0x1111);
        let isn = 7000u32;

        let mut syn = TcpHeader::new(4567, 443, isn, 64240);
        syn.syn = true;
        let frame = ipv6_tcp(client, server, syn, &[]);

        let reply = refuse_v6(&bal, &frame).expect("a reply");
        let sliced = SlicedPacket::from_ip(&reply).unwrap();
        let Some(TransportSlice::Tcp(tcp)) = sliced.transport else {
            panic!("not TCP")
        };
        assert!(tcp.rst() && tcp.ack());
        assert_eq!(tcp.source_port(), 443);
        assert_eq!(tcp.destination_port(), 4567);
        assert_eq!(tcp.acknowledgment_number(), isn + 1);
        let Some(NetSlice::Ipv6(net)) = sliced.net else {
            panic!("not IPv6")
        };
        assert_eq!(net.header().source_addr(), server);
        assert_eq!(net.header().destination_addr(), client);
    }

    #[test]
    fn refused_ipv6_datagrams_get_a_port_unreachable() {
        let bal = refused_balancer();
        let client = Ipv6Addr::new(0xfd6e, 0x6d65, 0x7267, 0, 0, 0, 0, 2);
        let server = Ipv6Addr::new(0x2606, 0x4700, 0, 0, 0, 0, 0, 0x1111);

        let builder = PacketBuilder::ipv6(client.octets(), server.octets(), 64).udp(5353, 53);
        let mut frame = Vec::with_capacity(builder.size(5));
        builder.write(&mut frame, b"query").unwrap();

        let reply = refuse_v6(&bal, &frame).expect("a reply");
        let sliced = SlicedPacket::from_ip(&reply).unwrap();
        let Some(TransportSlice::Icmpv6(icmp)) = sliced.transport else {
            panic!("not ICMPv6")
        };
        assert!(matches!(
            icmp.icmp_type(),
            Icmpv6Type::DestinationUnreachable(DestUnreachableCode::Port)
        ));
        assert_eq!(icmp.payload(), frame.as_slice());
    }
}

#[cfg(test)]
mod v6_pass_tests {
    use super::*;
    use crate::balancer::V6Mode;
    use std::net::{Ipv4Addr, Ipv6Addr, SocketAddrV4};
    use std::sync::Arc;

    fn refused_balancer() -> Balancer {
        let bal = Balancer::new(Arc::new(Scheduler::new()));
        bal.set_v6_mode(V6Mode::Off);
        bal
    }

    #[test]
    fn established_ipv6_flows_keep_passing() {
        let bal = refused_balancer();
        let client = Ipv6Addr::new(0xfd6e, 0x6d65, 0x7267, 0, 0, 0, 0, 2);
        let server = Ipv6Addr::new(0x2606, 0x4700, 0, 0, 0, 0, 0, 0x1111);
        let mut data = TcpHeader::new(4567, 443, 7001, 64240);
        data.ack = true;
        data.acknowledgment_number = 9001;
        let builder = PacketBuilder::ipv6(client.octets(), server.octets(), 64).tcp_header(data);
        let mut frame = Vec::new();
        builder.write(&mut frame, b"hello").unwrap();
        assert!(refuse_v6(&bal, &frame).is_none());
    }

    #[test]
    fn ipv4_skips_the_ipv6_check_entirely() {
        let bal = refused_balancer();
        let client = SocketAddrV4::new(Ipv4Addr::new(10, 0, 0, 2), 4567);
        let server = SocketAddrV4::new(Ipv4Addr::new(192, 0, 2, 10), 443);
        let mut syn = TcpHeader::new(client.port(), server.port(), 7000, 64240);
        syn.syn = true;
        let builder =
            PacketBuilder::ipv4(client.ip().octets(), server.ip().octets(), 64).tcp_header(syn);
        let mut frame = Vec::new();
        builder.write(&mut frame, &[]).unwrap();
        assert!(refuse_v6(&bal, &frame).is_none());
    }
}
