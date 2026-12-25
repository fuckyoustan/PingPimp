use super::*;
use std::os::fd::{AsRawFd, OwnedFd};
use std::os::unix::net::UnixStream;
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

const DIR: &str = "/data/adb/pingpimp";
const MODULE: &str = "/data/adb/modules/pingtweakd";
const HEARTBEAT: Duration = Duration::from_secs(5);
type Snapshot = Mutex<String>;
type Requests = mpsc::SyncSender<(String, mpsc::Sender<String>, Instant)>;

pub(super) fn session(mut stream: UnixStream, tx: &Requests, status: &Snapshot) -> io::Result<()> {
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
        let deadline = Instant::now()
            + Duration::from_secs(if matches!(verb, "restore" | "uninstall") {
                120
            } else {
                15
            });
        tx.try_send((line, send, deadline)).map_err(|_| invalid())?;
        loop {
            match recv.recv_timeout(HEARTBEAT) {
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
fn connect(tx: Requests, status: Arc<Snapshot>) {
    loop {
        for dir in ["/data/user/0", "/data/data", "/data/user/10"] {
            if let Ok(file) =
                crate::ipc::connect(&Path::new(dir).join("org.pingpimp/files/pingpimp.sock"))
            {
                let _ = session(OwnedFd::from(file).into(), &tx, &status);
                break;
            }
        }
        thread::sleep(Duration::from_secs(1));
    }
}

fn tick(s: &mut protocol::State, probes: &mut observe::Probes, now: u64) {
    s.metrics = probes.read(now, s.cfg.on("auto"));
    let actions = s.policy.step(now, &s.cfg, &s.metrics);
    if !actions.is_empty() {
        let report = apply::reconcile(s.path, &actions);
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
    let boot = fs::read_to_string("/proc/sys/kernel/random/boot_id").unwrap_or_default();
    let mut s = protocol::State::open(&path, load_settings(&path, boot.trim())?);
    if args.contains(&"--restore") {
        return s.restore();
    }
    let (tx, rx) = mpsc::sync_channel(1);
    let status = Arc::new(Mutex::new(s.status()));
    let cache = status.clone();
    thread::spawn(move || connect(tx, cache));
    let start = Instant::now();
    let now = || start.elapsed().as_millis() as u64;
    let mut probes = observe::Probes::default();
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
            tick(&mut s, &mut probes, now());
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
        match rx.recv_timeout(Duration::from_millis(wait)) {
            Err(mpsc::RecvTimeoutError::Timeout) => continue,
            Err(_) => return Err(invalid()),
            Ok((line, reply, deadline)) => {
                if Instant::now() >= deadline {
                    continue;
                }
                let mut response = protocol::dispatch(&line, &mut s);
                if s.remove {
                    let marker = Path::new(MODULE).join("remove");
                    if fs::write(&marker, b"").is_ok() {
                        let (exit, out) = observe::system("pm", &["uninstall", "org.pingpimp"]);
                        if exit == 0 && out.contains("Success") {
                            let _ = reply.send(response);
                            return Ok(());
                        }
                        fs::remove_file(marker)?;
                    }
                    s.remove = false;
                    response = format!("RES {} 1 {{}}", protocol::request(&line).unwrap().0);
                }
                let json = s.status();
                *status.lock().unwrap() = json;
                let _ = reply.send(response);
            }
        }
    }
}
pub fn run(args: &[&str]) -> i32 {
    match serve(args) {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("PingPimp: {e}");
            1
        }
    }
}
