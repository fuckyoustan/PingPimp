//! Commands used by the module scripts, the manager app and the WebUI.

use std::io::Read;
use std::os::unix::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::mpsc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::daemon::Daemon;
use crate::store::{Config, Store, DATA_DIR};
use crate::tuner::{Out, System};

pub struct Device;

/** Longer than the slowest engine command (MTU search), short enough to keep the daemon alive. */
const COMMAND_TIMEOUT: Duration = Duration::from_secs(60);

/** Runs `command` in its own process group. None when it did not finish in `limit`; the group is killed. */
fn capture(command: &mut Command, limit: Duration) -> Option<Out> {
    let deadline = Instant::now() + limit;
    let spawned = command.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::null()).process_group(0).spawn();
    let Ok(mut child) = spawned else { return Some(Out { ok: false, text: String::new() }) };
    let mut pipe = child.stdout.take()?;
    let (sender, receiver) = mpsc::channel();
    std::thread::spawn(move || {
        let mut bytes = Vec::new();
        let _ = pipe.read_to_end(&mut bytes);
        let _ = sender.send(bytes);
    });
    let bytes = receiver.recv_timeout(limit).ok();
    let mut status = None;
    while bytes.is_some() {
        status = child.try_wait().ok().flatten();
        if status.is_some() || Instant::now() >= deadline {
            break;
        }
        std::thread::sleep(Duration::from_millis(5));
    }
    match (bytes, status) {
        (Some(bytes), Some(status)) => {
            Some(Out { ok: status.success(), text: String::from_utf8_lossy(&bytes).into_owned() })
        }
        _ => {
            // SAFETY: plain syscall; the group id is the child that was spawned as its leader.
            unsafe { libc::kill(-(child.id() as i32), libc::SIGKILL) };
            let _ = child.wait();
            None
        }
    }
}

/** A command that hangs must not stop the daemon: give up on it and name it in the log. */
fn bounded(command: &mut Command, what: &str) -> Out {
    capture(command, COMMAND_TIMEOUT).unwrap_or_else(|| {
        if let Ok(store) = Store::open(DATA_DIR) {
            store.log("FAIL", &format!("Command timed out: {}", what.replace('\n', "; ")));
        }
        Out { ok: false, text: String::new() }
    })
}

impl System for Device {
    fn engine(&self, args: &[&str]) -> Out {
        bounded(Command::new("/proc/self/exe").args(args), &args.join(" "))
    }
    fn sh(&self, script: &str) -> Out {
        bounded(Command::new("/system/bin/sh").arg("-c").arg(script), script)
    }
    fn read(&self, path: &str) -> Option<String> {
        std::fs::read_to_string(path).ok()
    }
    fn list(&self, path: &str) -> Vec<String> {
        crate::util::list_dir_names(path)
    }
}

fn open() -> Result<Store, i32> {
    Store::open(DATA_DIR).map_err(|e| {
        eprintln!("cannot open {DATA_DIR}: {e} (run as root)");
        1
    })
}

fn pid_alive(store: &Store) -> bool {
    store.lock("daemon.lock", false).is_none()
}

/** `set k v [k v ...]` */
fn set(store: &Store, args: &[&str]) -> i32 {
    if args.is_empty() || !args.len().is_multiple_of(2) {
        eprintln!("usage: PingPimp set <key> <value> [<key> <value>...]");
        return 64;
    }
    let changes: Vec<(String, String)> = args.chunks(2).map(|c| (c[0].into(), c[1].into())).collect();
    match store.update(&changes) {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("{e}");
            65
        }
    }
}

fn status(store: &Store) -> i32 {
    println!("running={}", u8::from(pid_alive(store)));
    println!("paused={}", u8::from(store.path("paused").exists()));
    for (k, v) in store.config().pairs() {
        println!("cfg.{k}={v}");
    }
    for line in store.read("status.conf").lines() {
        println!("st.{line}");
    }
    0
}

/** `import k v`: one original value from the old app. The first value on record always wins. */
fn import(store: &Store, args: &[&str]) -> i32 {
    const RUNTIME: [&str; 6] = [
        "dns_original_mode",
        "dns_original_specifier",
        "saver_original_policy",
        "saver_original_ingress",
        "netstats_enabled",
        "wifi_verbose_logging_enabled",
    ];
    match args {
        [key, value] if RUNTIME.contains(key) || *key == "wifi_scan_always_enabled" => {
            if store.get(key).is_none() {
                store.put(key, Some(value));
            }
            0
        }
        ["category", value] => {
            let Some((package, preset)) = value.split_once('=') else { return 64 };
            if !crate::store::valid_package(package) || !crate::store::PRESETS.contains(&preset) {
                return 65;
            }
            let mut map = crate::store::parse_kv(&store.read("categories.conf"));
            map.insert(package.into(), preset.into());
            let body: String = map.iter().map(|(k, v)| format!("{k}={v}\n")).collect();
            i32::from(!store.write("categories.conf", &body))
        }
        _ => {
            eprintln!("usage: PingPimp import <original-key> <value> | category <package>=<preset>");
            64
        }
    }
}

fn screen_on() -> bool {
    let out = Device.sh("dumpsys power 2>/dev/null | grep -m1 mWakefulness=");
    !out.text.contains("Asleep") && !out.text.contains("Dozing")
}

fn network_ready() -> bool {
    let line = Device.engine(&["settle"]).text;
    line.contains("netd=running") && line.contains("iface=1")
}

/** `key=value` of every setting that differs, so the log shows what the daemon received. */
fn changes(old: &Config, new: &Config) -> Vec<String> {
    old.pairs()
        .into_iter()
        .zip(new.pairs())
        .filter(|(a, b)| a != b)
        .map(|(_, (k, v))| format!("{k}={v}"))
        .collect()
}

fn daemon(store: &Store) -> i32 {
    let Some(_guard) = store.lock("daemon.lock", false) else {
        eprintln!("PingPimp daemon is already running");
        return 0;
    };
    // Set by the boot service when "apply on boot" is off: wait for an explicit `apply`.
    let paused = store.path("paused");
    for _ in 0..30 {
        if network_ready() {
            break;
        }
        std::thread::sleep(std::time::Duration::from_secs(2));
    }
    store.log("INFO", "Daemon started");
    let mut daemon = Daemon::new(&Device, store);
    let started = Instant::now();
    let mut boot = true;
    let mut next_tick = 0;
    let mut seen = String::new();
    let mut reset = store.read("reset");
    loop {
        let now = started.elapsed().as_secs();
        if !paused.exists() {
            // Held while touching the device, so `restore` never runs in the middle of an apply.
            let _busy = store.lock("apply.lock", true);
            let marker = store.read("reset");
            if marker != reset {
                // `restore` already undid everything: forget what this process had applied.
                reset = marker;
                daemon = Daemon::new(&Device, store);
                seen = store.read("config.conf");
                daemon.assume_applied(store.config());
                next_tick = now;
            }
            let text = store.read("config.conf");
            if boot || text != seen {
                if !boot {
                    for change in changes(&Config::parse(&seen), &Config::parse(&text)) {
                        store.log("INFO", &format!("Setting: {change}"));
                    }
                }
                daemon.reconcile(store.config(), boot);
                if boot {
                    Device.engine(&["bootmisc"]);
                }
                seen = text;
                boot = false;
                next_tick = now;
            }
            if now >= next_tick {
                next_tick = now + daemon.tick(now, unix_time(), screen_on());
            }
        }
        std::thread::sleep(std::time::Duration::from_secs(2));
    }
}

fn unix_time() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/** Undoes every applied tweak and resets the settings. "Apply on boot" is kept. */
fn restore(store: &Store) -> i32 {
    let _busy = store.lock("apply.lock", true);
    let mut daemon = Daemon::new(&Device, store);
    let old = store.config();
    daemon.assume_applied(old.clone());
    daemon.restore_all();
    let fresh = Config { boot_apply: old.boot_apply, ..Config::default() };
    let body: String = fresh.pairs().iter().map(|(k, v)| format!("{k}={v}\n")).collect();
    let saved = store.write("config.conf", &body);
    let marker = format!("{} {}", unix_time(), std::process::id());
    i32::from(!(saved && store.write("reset", &marker)))
}

/** Returns None when `cmd` is not a daemon command, so the engine dispatch can take it. */
pub fn dispatch(cmd: &str, args: &[&str]) -> Option<i32> {
    if !matches!(cmd, "daemon" | "set" | "status" | "log" | "apply" | "restore" | "import" | "boot-pause") {
        return None;
    }
    let store = match open() {
        Ok(s) => s,
        Err(code) => return Some(code),
    };
    Some(match cmd {
        "daemon" => daemon(&store),
        "set" => set(&store, args),
        "status" => status(&store),
        "log" => {
            if args.first() == Some(&"clear") {
                store.write("log.txt", "");
            } else {
                print!("{}", store.read("log.txt"));
            }
            0
        }
        "apply" => {
            let _ = std::fs::remove_file(store.path("paused"));
            0
        }
        "boot-pause" => {
            if store.config().boot_apply {
                let _ = std::fs::remove_file(store.path("paused"));
            } else {
                store.write("paused", "");
            }
            0
        }
        "restore" => restore(&store),
        _ => import(&store, args),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sh(script: &str) -> Command {
        let mut c = Command::new("sh");
        c.arg("-c").arg(script);
        c
    }

    #[test]
    fn changes_lists_only_what_differs() {
        let mut new = Config::default();
        new.set("auto", "1").unwrap();
        assert_eq!(changes(&Config::default(), &new), ["auto=1"]);
    }

    #[test]
    fn capture_returns_output_and_status() {
        let out = capture(&mut sh("echo hi"), Duration::from_secs(5)).unwrap();
        assert!(out.ok);
        assert_eq!(out.text, "hi\n");
    }

    #[test]
    fn capture_gives_up_on_a_hanging_command() {
        // The second case exits at once but leaves a child holding the pipe.
        for script in ["sleep 20", "sleep 20 & echo started"] {
            let started = Instant::now();
            assert!(capture(&mut sh(script), Duration::from_millis(300)).is_none());
            assert!(started.elapsed() < Duration::from_secs(5), "{script}");
        }
    }
}
