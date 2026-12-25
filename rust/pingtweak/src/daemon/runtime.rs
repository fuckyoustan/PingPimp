use super::*;
use std::os::fd::{AsRawFd, OwnedFd};
use std::os::unix::net::UnixStream;
use std::thread;
use std::time::{Duration, Instant};

const DIR: &str = "/data/adb/pingpimp";
const INSTALL: &str = "/data/adb/pingtweakd";
const CONFIG: &str = "/data/adb/pingpimp/config.json";
const MODULE: &str = "/data/adb/modules/pingtweakd";

fn seconds(n: u64) -> Duration {
    Duration::from_secs(n)
}

pub(super) fn session(mut stream: UnixStream, cfg: &mut Config, path: &Path) -> io::Result<bool> {
    stream.set_read_timeout(Some(seconds(5)))?;
    stream.set_write_timeout(Some(seconds(5)))?;
    let mut reader = io::BufReader::new(stream.try_clone()?);
    if !hello(&frame(&mut reader)?) {
        return Err(invalid());
    }
    writeln!(
        stream,
        "HELLO 2 {} {{\"events\":true}}",
        env!("CARGO_PKG_VERSION")
    )?;
    let mut tick = Instant::now();
    let mut next = tick + seconds(5);
    let mut owner = TuningLease::default();
    let mut worker = Worker::default();
    loop {
        if owner.background(enabled(&cfg.0, "res")) && Instant::now() >= next {
            next = worker.schedule(cfg, path);
        }
        if tick.elapsed() >= seconds(5) {
            writeln!(stream, "EVT state {}", Value::Map(cfg.0.clone()).json())?;
            tick = Instant::now();
        }
        match reader.fill_buf() {
            Err(e)
                if matches!(
                    e.kind(),
                    io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
                ) =>
            {
                continue
            }
            other => {
                other?;
            }
        }
        let line = frame(&mut reader)?;
        let response = handle(&line, cfg, path);
        if response.split(' ').nth(2) == Some("0") {
            owner.update(&line);
            if matches!(line.split(' ').nth(2), Some("config" | "tuning")) {
                worker = Worker::default();
                next = Instant::now() + seconds(5);
            }
        }
        let uninstall = line
            .splitn(3, ' ')
            .nth(2)
            .and_then(parse_cmd)
            .is_some_and(|c| c.verb == "uninstall")
            && response.split(' ').nth(2) == Some("0");
        if uninstall {
            let (code, out) = execute(Path::new("/system/bin/pm"), &["uninstall", "org.pingpimp"]);
            if code == 0 && out.contains("Success") {
                let _ = writeln!(stream, "{response}");
                return Ok(true);
            }
            writeln!(
                stream,
                "RES {} 1 {{\"output\":{}}}",
                line.split(' ').nth(1).unwrap(),
                quote(&out)
            )?;
        } else {
            writeln!(stream, "{response}")?;
        }
    }
}

fn text<'a>(m: &'a Object, key: &str) -> &'a str {
    match m.get(key) {
        Some(Value::Text(s)) => s,
        _ => "",
    }
}
fn enabled(m: &Object, key: &str) -> bool {
    m.get(key) == Some(&Value::Bool(true))
}

#[derive(Default)]
struct Worker {
    sample: Option<(Instant, u64)>,
    last: String,
    iface: String,
    tether: bool,
    previous: String,
    since: Option<Instant>,
}

impl Worker {
    fn schedule(&mut self, cfg: &mut Config, path: &Path) -> Instant {
        if let Err(e) = self.tick(cfg, path) {
            eprintln!("background: {e}");
        }
        let interval = match cfg.0.get("smartauto") {
            Some(Value::Map(m)) => match m.get("interval") {
                Some(Value::Number(n)) => *n,
                _ => 30,
            },
            _ => 30,
        };
        Instant::now() + seconds(interval)
    }

    fn tick(&mut self, cfg: &mut Config, path: &Path) -> io::Result<()> {
        let Some(Value::Map(auto)) = cfg.0.get("smartauto") else {
            return Ok(());
        };
        let Some(Value::Map(t)) = auto.get("tweaks") else {
            return Ok(());
        };
        let smart = enabled(auto, "saved");
        let iface = crate::route::default_iface();
        if !crate::util::valid_iface(&iface) {
            return Ok(());
        }
        let mut preset = text(t, "preset");
        if smart {
            let pkg = crate::fg::foreground_package(Some("org.pingpimp"));
            if let Some(Value::Map(classes)) = t.get("apps") {
                let class = text(classes, &pkg);
                if !class.is_empty() {
                    preset = class;
                }
            }
            let bytes =
                crate::util::read_trim(&format!("/sys/class/net/{iface}/statistics/rx_bytes"))
                    .and_then(|s| s.parse::<u64>().ok())
                    .unwrap_or_default();
            let rate = self
                .sample
                .replace((Instant::now(), bytes))
                .filter(|_| self.iface == iface)
                .map_or(0, |(time, b)| {
                    bytes.saturating_sub(b) / time.elapsed().as_secs().max(1)
                });
            preset = profile(preset, !pkg.is_empty(), rate, self.last == "download");
            if self.previous != preset {
                self.previous = preset.into();
                self.since = Some(Instant::now());
            }
            if preset != self.last
                && !self.last.is_empty()
                && self.since.is_some_and(|s| s.elapsed() < seconds(5))
            {
                return Ok(());
            }
        }
        let call = |verb: &str, args: &[&str]| tracked(path, verb, args).0 == 0;
        for (key, kind) in [("appfirewall", "isolate"), ("boosted", "boost")] {
            let source = if key == "boosted" { t } else { &cfg.0 };
            if let Some(Value::List(packages)) = source.get(key) {
                if packages.is_empty() {
                    continue;
                }
                let action = if kind == "boost" {
                    if call("dscp", &[]) {
                        "dscp"
                    } else {
                        "mark"
                    }
                } else {
                    kind
                };
                let users = invoke("users", &[]).1;
                for user in users.lines().filter_map(|l| {
                    l.split_once("UserInfo{")?
                        .1
                        .split_once(':')?
                        .0
                        .parse::<u32>()
                        .ok()
                }) {
                    let rows = execute(
                        Path::new("/system/bin/pm"),
                        &["list", "packages", "-U", "--user", &user.to_string()],
                    )
                    .1;
                    for (pkg, uid) in rows
                        .lines()
                        .filter_map(|l| l.strip_prefix("package:")?.split_once(" uid:"))
                    {
                        if packages.iter().any(|p| p == pkg) {
                            call("firewall", &["ensure", action, uid.trim()]);
                        }
                    }
                }
            }
        }
        let tether = !crate::tweaks::iw_interfaces().aps.is_empty();
        if self.last == preset && self.iface == iface && self.tether == tether {
            return Ok(());
        }
        if self.iface != iface {
            for (verb, arg) in [
                ("nic", "off"),
                ("irq", "pin"),
                ("ksoft", "boost"),
                ("wifips", "off"),
            ] {
                if enabled(t, verb) {
                    call(verb, &[arg]);
                }
            }
            match text(t, "ipv6Mode") {
                "disable" => {
                    call("ipv6", &["off", "boot"]);
                }
                "optimize" => {
                    call("ipv6opt", &["on"]);
                }
                _ => (),
            }
            if enabled(t, "net_state") {
                call("wifi", &["set-scan-always-available", "disabled"]);
                call("wifi", &["set-verbose-logging", "disabled"]);
                call("settings", &["put", "netstats_enabled", "0"]);
            }
            if enabled(t, "saver") {
                call("policy", &["true"]);
            }
            if enabled(t, "conntrack") {
                let key = "/proc/sys/net/netfilter/nf_conntrack_max";
                capture(path, "sysctl-write", &[&format!("{key}=1")])?;
                if let Some(Value::List(row)) = originals(path)?.get(key) {
                    if let Some(n) = row
                        .last()
                        .and_then(|s| s.split_once('=')?.1.parse::<u32>().ok())
                    {
                        call(
                            "sysctl-write",
                            &[&format!(
                                "{key}={}",
                                n.saturating_mul(2).clamp(65536, 2147483647)
                            )],
                        );
                    }
                }
            }
            if smart && !tether {
                let mtu = invoke("mtu-search", &[]).1;
                let old = crate::util::read_trim(&format!("/sys/class/net/{iface}/mtu"))
                    .and_then(|s| s.parse::<u32>().ok())
                    .unwrap_or_default();
                if let Some(n) = mtu
                    .strip_prefix("MTU ")
                    .and_then(|s| s.parse::<u32>().ok())
                    .filter(|n| (1280..old).contains(n))
                {
                    call("setlink", &[&iface, "mtu", &n.to_string()]);
                }
            }
        }
        let originals = originals(path)?;
        if let Some(Value::List(values)) = t.get(preset) {
            let pairs: Vec<_> = values
                .iter()
                .filter_map(|s| {
                    let key = s.split_once('=')?.0;
                    if !safe_pair(s) || !Path::new(key).exists() {
                        return None;
                    }
                    if preset != "default" {
                        return Some(s.as_str());
                    }
                    if let Some(Value::List(words)) = originals.get(key) {
                        return words.last().map(String::as_str);
                    }
                    None
                })
                .collect();
            if !pairs.is_empty() {
                call("sysctl-write", &pairs);
            }
            call(
                "wifi",
                &[
                    "force-low-latency-mode",
                    if enabled(t, &format!("low_{preset}")) {
                        "enabled"
                    } else {
                        "disabled"
                    },
                ],
            );
        }
        let mut algo = text(t, "tcpAlgo");
        if smart && algo.is_empty() {
            let available =
                crate::util::read_trim("/proc/sys/net/ipv4/tcp_available_congestion_control")
                    .unwrap_or_default();
            let order = match preset {
                "game" => ["westwood", "bbr", "cubic"],
                "download" | "streaming" => ["bbr", "cubic", "reno"],
                _ => ["cubic", "bbr", "reno"],
            };
            algo = order
                .into_iter()
                .find(|x| available.split_whitespace().any(|v| v == *x))
                .unwrap_or("");
        }
        if !algo.is_empty() {
            call(
                "sysctl-write",
                &[&format!("/proc/sys/net/ipv4/tcp_congestion_control={algo}")],
            );
        }
        if enabled(t, "tc") {
            call("tc", &[preset, "1000", "1024"]);
        }
        let dns = text(
            t,
            if !smart {
                "dnsManual"
            } else if iface.starts_with("wlan") {
                "dnsWifi"
            } else {
                "dnsMobile"
            },
        );
        if dns != "default" && !dns.is_empty() {
            if tether {
                call("settings", &["put", "private_dns_mode", "opportunistic"]);
                call("settings", &["delete", "private_dns_specifier"]);
            } else if call("settings", &["put", "private_dns_specifier", dns]) {
                call("settings", &["put", "private_dns_mode", "hostname"]);
            }
        } else {
            for key in ["private_dns_specifier", "private_dns_mode"] {
                if let Some(Value::List(words)) = originals.get(key) {
                    invoke(
                        "settings",
                        &words[1..].iter().map(String::as_str).collect::<Vec<_>>(),
                    );
                }
            }
        }
        self.last = preset.into();
        self.iface = iface;
        self.tether = tether;
        let mut next = t.clone();
        next.insert("active".into(), Value::Text(self.last.clone()));
        cfg.update(path, Object::from([("tweaks".into(), Value::Map(next))]))
    }
}

fn wait_for_app_dir(cfg: &mut Config, path: &Path, userspace: bool, resume: bool) -> UnixStream {
    let start = Instant::now();
    let mut next = start;
    let mut worker = Worker::default();
    loop {
        for dir in ["/data/user/0", "/data/data", "/data/user/10"] {
            if let Ok(file) =
                crate::ipc::connect(&Path::new(dir).join("org.pingpimp/files/pingpimp.sock"))
            {
                return OwnedFd::from(file).into();
            }
        }
        if (resume || (!userspace && start.elapsed() >= seconds(300))) && Instant::now() >= next {
            next = worker.schedule(cfg, path);
        }
        thread::sleep(seconds(1));
    }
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
        libc::prctl(libc::PR_SET_NAME, c"pingtweakd".as_ptr(), 0, 0, 0);
    }
    let path = Path::new(CONFIG);
    migrate(path, Path::new("/data/local/tmp"))?;
    let mut cfg = Config::load(path)?;
    if args.contains(&"--restore") {
        return restore(&mut cfg, path);
    }
    if args.contains(&"-a") {
        cfg.update(
            path,
            Parser(r#"{"smartauto":true,"res":true}"#).object().unwrap(),
        )?;
    }
    loop {
        let userspace = enabled(&cfg.0, "userspace") && !args.contains(&"--userspace=false");
        let resume = enabled(&cfg.0, "res");
        let stream = thread::scope(|s| {
            s.spawn(|| wait_for_app_dir(&mut cfg, path, userspace, resume))
                .join()
                .unwrap()
        });
        if matches!(session(stream, &mut cfg, path), Ok(true)) {
            fs::write(Path::new(MODULE).join("remove"), b"")?;
            fs::remove_dir_all(INSTALL)?;
            fs::remove_dir_all(DIR)?;
            return Ok(());
        }
        thread::sleep(seconds(1));
    }
}

pub fn run(args: &[&str]) -> i32 {
    match serve(args) {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("pingtweakd: {e}");
            1
        }
    }
}
