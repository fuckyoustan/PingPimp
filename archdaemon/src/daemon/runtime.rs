use super::log::ActivityStatus;
use super::*;
#[cfg(all(test, windows))]
use std::net::TcpStream as UnixStream;
#[cfg(unix)]
use std::os::fd::{AsRawFd, OwnedFd};
#[cfg(unix)]
use std::os::unix::net::UnixStream;
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

const DIR: &str = "/data/adb/pingpimp";
const MODULE: &str = "/data/adb/modules/pingtweakd";
const HEARTBEAT: Duration = Duration::from_secs(5);
type Snapshot = Mutex<String>;
type Request = (String, mpsc::Sender<String>, Instant);
type Requests = mpsc::SyncSender<Request>;

fn request_timeout(verb: &str, data: &Object) -> Duration {
    Duration::from_secs(match verb {
        "restore" | "uninstall" => 120,
        "diagnostic" => match data.get("name") {
            Some(Value::Text(name)) if name == "ipv6check" => 35,
            Some(Value::Text(name)) if name == "softap" => 4,
            _ => 12,
        },
        _ => 15,
    })
}

fn diagnostic_worker(
    mut run: impl FnMut(&str, &[&str]) -> ResultLine + Send + 'static,
) -> Requests {
    let (tx, rx) = mpsc::sync_channel::<Request>(1);
    thread::spawn(move || {
        while let Ok((line, reply, deadline)) = rx.recv() {
            if Instant::now() < deadline {
                let _ = reply.send(protocol::diagnostic(&line, &mut run));
            }
        }
    });
    tx
}

pub(super) fn session(
    mut stream: UnixStream,
    tx: &Requests,
    diagnostics: &Requests,
    status: &Snapshot,
) -> io::Result<()> {
    stream.set_read_timeout(Some(HEARTBEAT))?;
    stream.set_write_timeout(Some(HEARTBEAT))?;
    let mut reader = io::BufReader::new(stream.try_clone()?);
    if !hello(&frame(&mut reader)?) {
        return Err(invalid());
    }
    writeln!(
        stream,
        "HELLO 3 {} {{\"events\":true}}",
        env!("CARGO_PKG_VERSION")
    )?;
    let mut last = Instant::now();
    let snapshot = || status.lock().unwrap().clone();
    loop {
        if last.elapsed() >= HEARTBEAT {
            writeln!(stream, "EVT state {}", snapshot())?;
            last = Instant::now();
        }
        match reader.fill_buf() {
            Err(e)
                if matches!(
                    e.kind(),
                    io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock
                ) =>
            {
                continue
            }
            other => {
                other?;
            }
        }
        let line = frame(&mut reader)?;
        let Some((id, verb, data)) = protocol::request(&line) else {
            return Err(invalid());
        };
        if verb == "ping" && data.is_empty() {
            writeln!(stream, "{}", protocol::ping(id))?;
            continue;
        }
        if verb == "status" && data.is_empty() {
            writeln!(stream, "RES {id} 0 {}", snapshot())?;
            continue;
        }
        let (send, recv) = mpsc::channel();
        let deadline = Instant::now() + request_timeout(verb, &data);
        let worker = if verb == "diagnostic" {
            diagnostics
        } else {
            tx
        };
        worker
            .try_send((line, send, deadline))
            .map_err(|_| invalid())?;
        loop {
            match recv
                .recv_timeout(HEARTBEAT.min(deadline.saturating_duration_since(Instant::now())))
            {
                Ok(response) => {
                    writeln!(stream, "{response}")?;
                    break;
                }
                Err(mpsc::RecvTimeoutError::Timeout) if Instant::now() < deadline => {
                    writeln!(stream, "EVT state {}", snapshot())?;
                    last = Instant::now();
                }
                _ => return Err(invalid()),
            }
        }
    }
}
#[cfg(unix)]
fn connect(tx: Requests, status: Arc<Snapshot>) {
    let diagnostics = diagnostic_worker(invoke);
    loop {
        for dir in ["/data/user/0", "/data/data", "/data/user/10"] {
            if let Ok(file) =
                crate::ipc::connect(&Path::new(dir).join("org.pingpimp/files/pingpimp.sock"))
            {
                let _ = session(OwnedFd::from(file).into(), &tx, &diagnostics, &status);
                break;
            }
        }
        thread::sleep(Duration::from_secs(1));
    }
}

fn tick(
    s: &mut protocol::State,
    now: u64,
    reconcile: impl FnOnce(&Path, &[policy::Action]) -> apply::Report,
) {
    let actions = s.policy.step(now, &s.cfg, &s.metrics);
    if !actions.is_empty() {
        let report = reconcile(s.path, &actions);
        for (ids, status) in [
            (&report.applied, ActivityStatus::Success),
            (&report.failed, ActivityStatus::Failed),
            (&report.skipped, ActivityStatus::Skip),
        ] {
            for id in ids {
                let _ = s.activity.append(id, status);
            }
        }
        s.policy.ack(&actions, &report.failed);
        for list in [&mut s.failed, &mut s.skipped] {
            list.retain(|id| !actions.iter().any(|a| a.id == id));
        }
        s.failed.extend(report.failed);
        s.skipped.extend(report.skipped);
        s.log(format!(
            "#{} OK: {}. Failed: {}. Skipped: {}",
            s.cfg.revision,
            report.applied.join(", "),
            s.failed.join(", "),
            s.skipped.join(", ")
        ));
    }
    if s.failed.is_empty() && s.skipped.is_empty() {
        s.applied = s.cfg.revision;
    }
    s.sequence += 1;
}
#[cfg(unix)]
fn serve(args: &[&str]) -> io::Result<()> {
    fs::create_dir_all(DIR)?;
    let mut pid = fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(false)
        .open(Path::new(DIR).join("daemon.pid"))?;
    if unsafe { libc::flock(pid.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
        return Err(io::Error::last_os_error());
    }
    pid.set_len(0)?;
    writeln!(pid, "{}", std::process::id())?;
    unsafe {
        libc::prctl(libc::PR_SET_NAME, c"PingPimp".as_ptr(), 0, 0, 0);
    }
    let path = Path::new(DIR).join("config.json");
    migrate(&path, Path::new("/data/local/tmp"))?;
    if args.contains(&"--restore") {
        return recover_journal(&path);
    }
    let boot = fs::read_to_string("/proc/sys/kernel/random/boot_id").unwrap_or_default();
    let mut s = protocol::State::open(&path, load_settings(&path, boot.trim())?);
    let _ = s.activity.append("PingPimp daemon", ActivityStatus::Info);
    let (tx, rx) = mpsc::sync_channel(1);
    let status = Arc::new(Mutex::new(s.status()));
    let cache = status.clone();
    thread::spawn(move || connect(tx, cache));
    let start = Instant::now();
    let now = || start.elapsed().as_millis() as u64;
    let mut probes = observe::Probes::default();
    drive(
        &mut s,
        &status,
        now,
        |t, smart| probes.read(t, smart),
        apply::reconcile,
        |wait| rx.recv_timeout(Duration::from_millis(wait)),
    )
}

fn finish_uninstall(
    state: &mut protocol::State,
    marker: &Path,
    uninstall: impl FnOnce() -> ResultLine,
) -> io::Result<bool> {
    let marked = fs::write(marker, b"").is_ok();
    state.remove = marked && {
        let (exit, out) = uninstall();
        exit == 0 && out.lines().any(|line| line.trim() == "Success")
    };
    state.record_outcome("uninstall", state.remove);
    if marked && !state.remove {
        fs::remove_file(marker)?;
    }
    Ok(state.remove)
}

fn drive(
    s: &mut protocol::State,
    status: &Snapshot,
    now: impl Fn() -> u64,
    mut probe: impl FnMut(u64, bool) -> policy::Observation,
    mut reconcile: impl FnMut(&Path, &[policy::Action]) -> apply::Report,
    mut receive: impl FnMut(u64) -> Result<Request, mpsc::RecvTimeoutError>,
) -> io::Result<()> {
    let mut wake_check = 0;
    loop {
        if s.cfg.running && !s.metrics.screen && now() >= wake_check && !s.due(now()) {
            if observe::system("dumpsys", &["power"])
                .1
                .contains("mWakefulness=Awake")
            {
                s.next = 0;
            }
            wake_check = now() + 15000;
        }
        if s.due(now()) {
            let t = now();
            s.metrics = probe(t, s.cfg.on("auto"));
            tick(s, t, &mut reconcile);
            s.next = now() + s.policy.interval;
            wake_check = now() + 15000;
            let json = s.status();
            *status.lock().unwrap() = json;
        }
        let wait = if s.cfg.running {
            s.next.saturating_sub(now()).min(15000)
        } else {
            60000
        };
        match receive(wait) {
            Err(mpsc::RecvTimeoutError::Timeout) => continue,
            Err(_) => return Err(invalid()),
            Ok((line, reply, deadline)) => {
                if Instant::now() >= deadline {
                    continue;
                }
                let mut response = protocol::dispatch(&line, s);
                if s.remove {
                    let marker = Path::new(MODULE).join("remove");
                    if finish_uninstall(s, &marker, || {
                        observe::system("pm", &["uninstall", "org.pingpimp"])
                    })? {
                        let _ = reply.send(response);
                        return Ok(());
                    }
                    response = format!("RES {} 1 {{}}", protocol::request(&line).unwrap().0);
                }
                let json = s.status();
                *status.lock().unwrap() = json;
                let _ = reply.send(response);
            }
        }
    }
}
#[cfg(unix)]
pub fn run(args: &[&str]) -> i32 {
    match serve(args) {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("PingPimp: {e}");
            1
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn pair() -> (UnixStream, UnixStream) {
        #[cfg(unix)]
        {
            UnixStream::pair().unwrap()
        }
        #[cfg(windows)]
        {
            let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
            let app = UnixStream::connect(listener.local_addr().unwrap()).unwrap();
            (app, listener.accept().unwrap().0)
        }
    }

    #[test]
    fn diagnostic_does_not_reach_state_owner() {
        let (mut app, socket) = pair();
        let (tx, rx) = mpsc::sync_channel(1);
        let (entered, started) = mpsc::channel();
        let (release, gate) = mpsc::channel();
        let diagnostic = diagnostic_worker(move |verb, _| {
            assert_eq!(verb, "ipv6check");
            entered.send(()).unwrap();
            gate.recv_timeout(Duration::from_secs(3)).unwrap();
            (0, "unreachable".into())
        });
        let peer = thread::spawn(move || session(socket, &tx, &diagnostic, &Snapshot::default()));
        app.write_all(b"HELLO 3 test {}\nREQ 4 diagnostic {\"name\":\"ipv6check\"}\n")
            .unwrap();
        app.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        let mut reader = io::BufReader::new(app);
        assert!(hello(&frame(&mut reader).unwrap()));
        started.recv_timeout(Duration::from_secs(2)).unwrap();
        assert!(rx.try_recv().is_err());
        assert_eq!(
            request_timeout(
                "diagnostic",
                &Parser(r#"{"name":"ipv6check"}"#).object().unwrap()
            ),
            Duration::from_secs(35)
        );
        release.send(()).unwrap();
        assert_eq!(
            frame(&mut reader).unwrap(),
            r#"RES 4 0 {"output":"unreachable"}"#
        );
        drop(reader);
        peer.join().unwrap().unwrap_err();
    }

    #[test]
    fn uninstall_logs_only_the_final_outcome() {
        for case in ["no-marker", "pm-error", "success"] {
            let dir = crate::util::tests::scratch(case);
            let path = dir.join("config.json");
            let cfg = Settings::from_legacy(&Object::new()).unwrap();
            let mut state = protocol::State::open(&path, cfg);
            protocol::dispatch("REQ 7 uninstall {}", &mut state);
            assert!(state.remove);
            assert!(state.activity.page(0, None).unwrap().text.is_empty());
            assert!(state.logs.is_empty());
            let marker = dir.join(if case == "no-marker" {
                "missing/remove"
            } else {
                "remove"
            });
            let removed = finish_uninstall(&mut state, &marker, || {
                assert!(marker.exists());
                match case {
                    "success" => (0, "Success".into()),
                    "pm-error" => (1, "Failure".into()),
                    _ => panic!(),
                }
            })
            .unwrap();
            assert_eq!(removed, case == "success");
            assert_eq!(marker.exists(), removed);
            assert_eq!(state.remove, removed);
            let log = state.activity.page(0, None).unwrap().text;
            assert_eq!(log.lines().count(), 1);
            assert!(log.ends_with(if removed {
                "uninstall | SUCCESS\n"
            } else {
                "uninstall | FAILED\n"
            }));
            assert_eq!(
                state.logs,
                [if removed {
                    "uninstall: OK"
                } else {
                    "uninstall: failed"
                }]
            );
            fs::remove_dir_all(dir).unwrap();
        }
    }

    #[test]
    fn ticks_without_manager_and_slow_peer_does_not_pause_ticks() {
        for mode in ["absent", "stalled", "rejected", "disconnected"] {
            let (tx, rx) = mpsc::sync_channel(1);
            let status = Arc::new(Snapshot::default());
            let (mut app, socket) = pair();
            let client_cache = status.clone();
            let channel = tx.clone();
            let mut peer = (mode != "absent")
                .then(|| thread::spawn(move || session(socket, &channel, &channel, &client_cache)));
            app.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
            let mut reader = io::BufReader::new(app.try_clone().unwrap());
            if mode == "rejected" {
                app.write_all(b"HELLO 2 old {}\n").unwrap();
                peer.take().unwrap().join().unwrap().unwrap_err();
            } else if mode != "absent" {
                app.write_all(b"HELLO 3 test {}\n").unwrap();
                assert!(hello(&frame(&mut reader).unwrap()));
                if mode == "disconnected" {
                    app.shutdown(std::net::Shutdown::Write).unwrap();
                    peer.take().unwrap().join().unwrap().unwrap_err();
                } else {
                    app.write_all(b"REQ 9 sta").unwrap();
                }
            }
            let mut cfg = Settings::from_legacy(&Object::new()).unwrap();
            cfg.patch(&Parser(r#"{"tc":true}"#).object().unwrap())
                .unwrap();
            cfg.running = true;
            let dir = std::env::temp_dir().join(format!("tick-{mode}-{}", std::process::id()));
            fs::create_dir_all(&dir).unwrap();
            let path = dir.join("config.json");
            let mut state = protocol::State::open(&path, cfg);
            let clock = std::cell::Cell::new(0);
            let mut samples = vec![];
            let result = drive(
                &mut state,
                &status,
                || clock.get(),
                |now, _| {
                    samples.push(now);
                    policy::Observation {
                        screen: true,
                        iface: "wlan0".into(),
                        hotspot: Some(false),
                        vpn: now < 120000,
                        ..Default::default()
                    }
                },
                |path, actions| {
                    let guarded: Vec<_> = actions
                        .iter()
                        .filter(|a| a.value == "defer:")
                        .cloned()
                        .collect();
                    apply::reconcile(path, &guarded)
                },
                |wait| {
                    assert!(rx.try_recv().is_err());
                    if clock.get() >= 120000 {
                        return Err(mpsc::RecvTimeoutError::Disconnected);
                    }
                    assert!(wait > 0);
                    if clock.get() == 60000 {
                        let body = Parser(&status.lock().unwrap()).object().unwrap();
                        assert_eq!(body["applied"], Value::Number(0));
                        assert_eq!(body["skipped"], Value::List(vec!["tc".into()]));
                    }
                    clock.set(clock.get() + wait);
                    Err(mpsc::RecvTimeoutError::Timeout)
                },
            );
            assert!(result.is_err());
            assert_eq!(samples, [0, 60000, 120000], "{mode}");
            assert_eq!(state.applied, state.cfg.revision);
            let text = fs::read_to_string(dir.join("pingpimp.log")).unwrap();
            assert!(text.contains("tc | SKIP\n"));
            fs::remove_dir_all(dir).unwrap();
            if let Some(peer) = peer {
                app.write_all(b"tus {}\n").unwrap();
                assert!(frame(&mut reader).unwrap().contains("\"seq\":3"));
                app.shutdown(std::net::Shutdown::Write).unwrap();
                peer.join().unwrap().unwrap_err();
            }
        }
    }
}
