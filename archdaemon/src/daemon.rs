use archconfig::{presets, quote, Activation, Object, Parser, Settings, Value};
#[path = "daemon/apply.rs"]
mod apply;
#[path = "daemon/backup.rs"]
mod backup;
#[path = "daemon/log.rs"]
mod log;
#[path = "daemon/observe.rs"]
mod observe;
#[path = "daemon/policy.rs"]
mod policy;
#[path = "daemon/protocol.rs"]
mod protocol;
use std::io::{BufRead, Read};

fn frame(reader: &mut impl BufRead) -> io::Result<String> {
    let mut line = String::new();
    reader.take(65537).read_line(&mut line)?;
    if line.pop() != Some('\n') {
        return Err(invalid());
    }
    Ok(line)
}

fn hello(line: &str) -> bool {
    let mut fields = line.splitn(4, ' ');
    fields.next() == Some("HELLO")
        && fields.next() == Some("3")
        && fields.next().is_some_and(|v| !v.is_empty())
        && fields
            .next()
            .is_some_and(|caps| Parser(caps).object().is_some())
}

#[derive(Debug, PartialEq)]
struct Cmd {
    verb: String,
    args: Vec<String>,
    set: Option<Object>,
}

fn parse_cmd(line: &str) -> Option<Cmd> {
    let (verb, payload) = line.split_once(' ').unwrap_or((line, "{}"));
    let mut map = Parser(payload).object()?;
    let mut set = None;
    let args = match (verb, map.remove("args"), map.remove("set")) {
        ("config", None, Some(Value::Map(changes))) => {
            set = Some(changes);
            vec![]
        }
        ("config", _, _) => return None,
        (_, Some(Value::List(args)), None) => args,
        (_, None, None) => vec![],
        _ => return None,
    };
    let arity = match verb {
        "selftest" | "snapshot" | "settle" | "qdisc" | "tclear" | "ipv6check" | "retrans"
        | "bincheck" | "bootmisc" | "route" | "routedetails" | "softap" | "mtu-search" | "ping"
        | "config" | "status" | "restore" | "uninstall" => 0..=0,
        "users" | "doze" | "dscp" => 0..=0,
        "settings" | "restore-dns" => 2..=3,
        "firewall" => 3..=3,
        "wifi" => 2..=2,
        "policy" => 1..=1,
        "fg" | "hwtweak" => 0..=1,
        "nic" | "wifips" | "ifstat" | "wifilink" | "ksoft" | "rtboost" | "irq" | "ipv6opt"
        | "getprop" => 1..=1,
        "ipv6" => 2..=2,
        "tc" | "setlink" | "health" => 3..=3,
        "sysctl-read" | "sysctl-write" => 1..=512,
        _ => return None,
    };
    (map.is_empty() && arity.contains(&args.len())).then(|| Cmd {
        verb: verb.into(),
        args,
        set,
    })
}

use std::{
    fs,
    io::{self, Write},
    path::Path,
};

fn invalid() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "invalid config")
}

fn persist(path: &Path, data: &str) -> io::Result<()> {
    let tmp = path.with_extension("new");
    let mut options = fs::OpenOptions::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    let mut file = options.create(true).write(true).truncate(true).open(&tmp)?;
    file.write_all(data.as_bytes())?;
    file.sync_all()?;
    drop(file);
    fs::rename(tmp, path)?;
    #[cfg(unix)]
    fs::File::open(path.parent().ok_or_else(invalid)?)?.sync_all()?;
    Ok(())
}

fn load_settings(path: &Path, boot: &str) -> io::Result<Settings> {
    let raw = match fs::read_to_string(path) {
        Ok(data) => Parser(&data).object().ok_or_else(invalid)?,
        Err(e) if e.kind() == io::ErrorKind::NotFound => Object::new(),
        Err(e) => return Err(e),
    };
    let mut s = Settings::from_legacy(&raw)?;
    s.running = Activation::resume(&s, boot).active;
    s.boot_id = boot.into();
    let encoded = s.encode();
    if !raw.is_empty() && !raw.contains_key("schema") && !path.with_extension("v2").exists() {
        persist(&path.with_extension("v2"), &fs::read_to_string(path)?)?;
    }
    if Value::Map(raw).json() != encoded {
        persist(path, &encoded)?;
    }
    Ok(s)
}

type ResultLine = (i32, String);

pub(crate) fn identity(uid: u32, packages: &str, pin: &str, hash: &str) -> bool {
    pin.len() == 64
        && pin.bytes().all(|b| b.is_ascii_hexdigit())
        && pin == hash
        && packages
            .lines()
            .any(|l| l.trim() == format!("package:org.pingpimp uid:{uid}"))
}

pub(crate) fn execute(program: &Path, args: &[&str]) -> ResultLine {
    if let ["ipv6", mode, "live"] = args {
        return supervised_ipv6(
            mode,
            |a, t| crate::util::run_bounded(program, a, t),
            crate::ipv6::reattach_live,
        );
    }
    let seconds = match args.first().copied() {
        Some("ipv6") => 90,
        Some("health" | "ipv6check" | "mtu-search" | "uninstall") => 30,
        _ => 10,
    };
    crate::util::run_bounded(program, args, seconds)
}

// The APN worker can time out. Only its supervisor may start the airplane cycle.
fn supervised_ipv6(
    mode: &str,
    run: impl FnOnce(&[&str], u64) -> ResultLine,
    cycle: impl FnOnce() -> (usize, usize),
) -> ResultLine {
    let result = run(&["ipv6", mode, "live", "--defer-reattach"], 90);
    let Some(summary) = result.1.strip_prefix("REATTACH\n") else {
        return result;
    };
    if result.0 != 0 {
        return result;
    }
    let Some(total) = ipv6_completed_count(summary) else {
        return (1, result.1);
    };
    let (missed, cycles) = cycle();
    if cycles == 0 {
        return (0, format!("CYCLE_SKIPPED\n{summary}"));
    }
    let status = if missed == 0 {
        ""
    } else {
        "MISS AIRPLANE_RESTORE\n"
    };
    (
        i32::from(missed > 0),
        format!("{status}RESULT {missed} {}", total.saturating_add(cycles)),
    )
}

fn firewall(action: &str, kind: &str, uid: &str) -> ResultLine {
    let mut failed = false;
    for tool in ["/system/bin/iptables", "/system/bin/ip6tables"] {
        let mut rule = vec!["-w", "3"];
        if kind != "isolate" {
            rule.extend(["-t", "mangle"]);
        }
        let pos = rule.len();
        rule.extend(["-C", "OUTPUT", "-m", "owner", "--uid-owner", uid, "-j"]);
        match kind {
            "isolate" => rule.push("REJECT"),
            "dscp" => rule.extend(["DSCP", "--set-dscp", "46"]),
            _ => rule.extend(["MARK", "--set-mark", "0x40000000/0x40000000"]),
        }
        let mut run = |op| {
            rule[pos] = op;
            execute(Path::new(tool), &rule).0
        };
        match action {
            "remove" => {
                for _ in 0..32 {
                    if run("-D") != 0 {
                        break;
                    }
                }
                failed |= run("-C") != 1;
            }
            "ensure" => {
                if run("-C") != 0 {
                    run("-I");
                }
                failed |= run("-C") != 0;
            }
            _ => failed |= run("-C") != 0,
        }
    }
    (failed as i32, String::new())
}

fn invoke_key_invalid(key: &str) -> bool {
    !matches!(
        key,
        "wifi_scan_always_enabled"
            | "wifi_verbose_logging_enabled"
            | "netstats_enabled"
            | "ingress_rate_limit_bytes_per_second"
            | "private_dns_mode"
            | "private_dns_specifier"
    )
}

fn invoke(verb: &str, a: &[&str]) -> ResultLine {
    let bad = (64, String::new());
    let android = |tool: &str, args: &[&str]| execute(&Path::new("/system/bin").join(tool), args);
    match verb {
        "users" => return android("pm", &["list", "users"]),
        "doze" => return android("dumpsys", &["deviceidle", "whitelist", "+org.pingpimp"]),
        "restore-dns" if !matches!(a[1], "private_dns_mode" | "private_dns_specifier") => {
            return bad
        }
        "settings" | "restore-dns" => {
            let key = a[1];
            if invoke_key_invalid(key) {
                return bad;
            }
            return match a {
                ["get" | "delete", _] => android("settings", &[a[0], "global", key]),
                ["put", _, v]
                    if !v.is_empty()
                        && v.len() <= 253
                        && v.bytes()
                            .all(|b| b.is_ascii_alphanumeric() || b".-".contains(&b)) =>
                {
                    android("settings", &["put", "global", key, v])
                }
                _ => bad,
            };
        }
        "policy" => {
            return match a[0] {
                "get" => android("cmd", &["netpolicy", "get", "restrict-background"]),
                "true" | "false" => {
                    android("cmd", &["netpolicy", "set", "restrict-background", a[0]])
                }
                _ => bad,
            }
        }
        "wifi" => {
            if !matches!(a[1], "enabled" | "disabled") {
                return bad;
            }
            return match a[0] {
                "force-low-latency-mode" | "set-scan-always-available" => {
                    android("cmd", &["wifi", a[0], a[1]])
                }
                "set-verbose-logging" => android(
                    "cmd",
                    &[
                        "wifi",
                        a[0],
                        a[1],
                        "-l",
                        if a[1] == "enabled" { "1" } else { "0" },
                    ],
                ),
                _ => bad,
            };
        }
        "dscp" => {
            let result = firewall("ensure", "dscp", "99999");
            firewall("remove", "dscp", "99999");
            return result;
        }
        "firewall" => {
            if !matches!(a[0], "ensure" | "remove" | "check")
                || !matches!(a[1], "isolate" | "dscp" | "mark")
                || !matches!(a[2].parse::<u32>(), Ok(10000..=2147483647))
            {
                return bad;
            }
            return firewall(a[0], a[1], a[2]);
        }
        "health"
            if !matches!(a[0].parse::<u32>(), Ok(1..=10))
                || !matches!(a[1].parse::<u32>(), Ok(1..=5000))
                || a[2].parse::<std::net::IpAddr>().is_err() =>
        {
            return bad
        }
        "sysctl-write" if !a.iter().all(|arg| safe_pair(arg)) => return bad,
        "sysctl-read" if !a.iter().all(|arg| safe_key(arg)) => return bad,
        _ => (),
    }
    let Ok(exe) = std::env::current_exe() else {
        return bad;
    };
    execute(&exe, &[&[verb][..], a].concat())
}

fn safe_key(key: &str) -> bool {
    key.starts_with("/proc/sys/net/")
        && !key.contains("..")
        && key
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_/-".contains(&b))
}

fn safe_pair(pair: &str) -> bool {
    pair.split_once('=').is_some_and(|(k, v)| {
        safe_key(k)
            && !v.is_empty()
            && v.len() <= 128
            && v.bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"_- \t".contains(&b))
    })
}

fn remember(actions: &mut Object, key: &str, args: &[&str]) {
    actions
        .entry(key.into())
        .or_insert_with(|| Value::List(args.iter().map(|s| s.to_string()).collect()));
}

fn originals(path: &Path) -> io::Result<Object> {
    match fs::read_to_string(path.with_extension("undo")) {
        Ok(data) => Parser(&data).object().ok_or_else(invalid),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(Object::new()),
        Err(e) => Err(e),
    }
}

fn migrate(path: &Path, legacy: &Path) -> io::Result<()> {
    let dir = path.parent().ok_or_else(invalid)?;
    for (name, verb, args) in [
        ("apn_backup", "ipv6", &["ipv6", "on", "live"][..]),
        ("ipv6opt_backup", "ipv6opt", &["ipv6opt", "off"][..]),
    ] {
        let source = legacy.join(format!("pingpimp_{name}"));
        let Some(body) = crate::util::read_backup(source.to_str().ok_or_else(invalid)?)? else {
            continue;
        };
        let valid = if verb == "ipv6" {
            crate::ipv6::valid_backup(&body)
        } else {
            !crate::ipv6opt::parse_backup(&body).is_empty()
        };
        if !valid {
            return Err(invalid());
        }
        let dest = dir.join(name);
        let dest = dest.to_str().ok_or_else(invalid)?;
        match crate::util::read_backup(dest)? {
            Some(saved) if saved == body => (),
            None if crate::util::write_backup(dest, &body) => (),
            _ => return Err(invalid()),
        }
        let mut actions = originals(path)?;
        remember(&mut actions, verb, args);
        persist(&path.with_extension("undo"), &Value::Map(actions).json())?;
        fs::remove_file(source)?;
    }
    Ok(())
}

fn queue_key(key: &str) -> bool {
    if key == "/proc/sys/net/core/rps_sock_flow_entries" {
        return true;
    }
    let Some(rest) = key.strip_prefix("/sys/class/net/") else {
        return false;
    };
    let Some((iface, queue)) = rest.split_once("/queues/") else {
        return false;
    };
    let Some((number, field)) = queue.split_once('/') else {
        return false;
    };
    let prefix = match field {
        "rps_cpus" | "rps_flow_cnt" => "rx-",
        "xps_cpus" => "tx-",
        _ => return false,
    };
    crate::util::valid_iface(iface)
        && number
            .strip_prefix(prefix)
            .is_some_and(|n| n.parse::<u32>().is_ok())
}

fn queue_write(
    path: &Path,
    key: &str,
    value: &str,
    old: Option<&str>,
    write: impl FnOnce(&str, &str) -> bool,
) -> bool {
    let Some(old) = old else { return false };
    if !queue_key(key) || old.is_empty() || !old.bytes().all(|b| b.is_ascii_hexdigit() || b == b',')
    {
        return false;
    }
    if old == value {
        return true;
    }
    let Ok(mut actions) = originals(path) else {
        return false;
    };
    if actions.contains_key(key) {
        return write(key, value);
    }
    let undo = path.with_extension("undo");
    remember(&mut actions, key, &["queue", old]);
    if persist(&undo, &Value::Map(actions.clone()).json()).is_err() {
        return false;
    }
    if write(key, value) {
        return true;
    }
    actions.remove(key);
    let _ = persist(&undo, &Value::Map(actions).json());
    false
}

fn capture(path: &Path, verb: &str, args: &[&str]) -> io::Result<()> {
    let mut actions = originals(path)?;
    let count = actions.len();
    match (verb, args) {
        ("sysctl-write", pairs) => {
            for pair in pairs {
                if !safe_pair(pair) {
                    return Err(invalid());
                }
                let key = pair.split_once('=').unwrap().0;
                if !actions.contains_key(key) {
                    let old = fs::read_to_string(key)?
                        .split_whitespace()
                        .collect::<Vec<_>>()
                        .join(" ");
                    if !safe_pair(&format!("{key}={old}")) {
                        return Err(invalid());
                    }
                    remember(&mut actions, key, &[verb, &format!("{key}={old}")]);
                }
            }
        }
        ("settings", ["put" | "delete", key, ..]) if !actions.contains_key(*key) => {
            let (code, val) = invoke(verb, &["get", key]);
            if code != 0 {
                return Err(invalid());
            }
            if val == "null" || val.is_empty() {
                remember(&mut actions, key, &[verb, "delete", key]);
            } else {
                remember(&mut actions, key, &[verb, "put", key, &val]);
            }
        }
        ("policy", ["true" | "false"]) if !actions.contains_key(verb) => {
            let (code, out) = invoke(verb, &["get"]);
            if code != 0 || !(out.contains("enabled") || out.contains("disabled")) {
                return Err(invalid());
            }
            remember(
                &mut actions,
                verb,
                &[
                    verb,
                    if out.contains("enabled") {
                        "true"
                    } else {
                        "false"
                    },
                ],
            );
        }
        ("wifi", [key, _]) if !actions.contains_key(*key) => {
            let original = match *key {
                "force-low-latency-mode" => "disabled",
                "set-scan-always-available" | "set-verbose-logging" => {
                    let setting = if *key == "set-verbose-logging" {
                        "wifi_verbose_logging_enabled"
                    } else {
                        "wifi_scan_always_enabled"
                    };
                    let (code, val) = invoke("settings", &["get", setting]);
                    if code != 0 {
                        return Err(invalid());
                    }
                    if val == "1" {
                        "enabled"
                    } else {
                        "disabled"
                    }
                }
                _ => return Err(invalid()),
            };
            remember(&mut actions, key, &[verb, key, original]);
        }
        ("setlink", [iface, what, _]) if crate::util::valid_iface(iface) => {
            let file = match *what {
                "mtu" => "mtu",
                "txqlen" => "tx_queue_len",
                _ => return Err(invalid()),
            };
            let key = format!("/sys/class/net/{iface}/{file}");
            let old = fs::read_to_string(&key)?;
            remember(&mut actions, &key, &[verb, iface, what, old.trim()]);
        }
        ("firewall", ["ensure", kind, uid]) => remember(
            &mut actions,
            &format!("{kind}:{uid}"),
            &[verb, "remove", kind, uid],
        ),
        ("ipv6", ["off", _]) => remember(&mut actions, verb, &[verb, "on", "live"]),
        ("ipv6opt", ["on"]) => remember(&mut actions, verb, &[verb, "off"]),
        ("tc", _) => remember(&mut actions, verb, &["tclear"]),
        ("nic" | "wifips", ["off"]) => remember(&mut actions, verb, &[verb, "on"]),
        ("irq" | "ksoft" | "rtboost", ["boost" | "pin"]) => {
            remember(&mut actions, verb, &[verb, "restore"])
        }
        _ => (),
    }
    if count != actions.len() {
        persist(&path.with_extension("undo"), &Value::Map(actions).json())?;
    }
    Ok(())
}

fn tracked(path: &Path, verb: &str, a: &[&str]) -> ResultLine {
    if verb == "hwtweak" {
        if a == ["restore"] {
            let failed = undo_actions(path, |key| queue_key(key)).is_err();
            return (failed as i32, format!("RESTORE_FAILED {}", failed as i32));
        }
        let output = crate::tweaks::apply_hw_with(crate::tweaks::iw_interfaces(), |key, val| {
            let old = crate::util::read_trim(key);
            queue_write(path, key, val, old.as_deref(), crate::util::write_sys)
        });
        return (0, output);
    }
    tracked_with(path, verb, a, invoke)
}

fn clear_misses(actions: &mut Object, before: &Object, pairs: &[&str], out: &str) {
    for key in out.lines().filter_map(|line| line.strip_prefix("MISS ")) {
        // Duplicate keys can have a successful write in the same batch.
        if !before.contains_key(key)
            && pairs
                .iter()
                .filter(|pair| pair.split_once('=').is_some_and(|(k, _)| k == key))
                .count()
                == 1
        {
            actions.remove(key);
        }
    }
}

fn tracked_with(
    path: &Path,
    verb: &str,
    a: &[&str],
    run: impl FnOnce(&str, &[&str]) -> ResultLine,
) -> ResultLine {
    if verb == "firewall"
        && (!matches!(a[1], "isolate" | "dscp" | "mark")
            || !matches!(a[2].parse::<u32>(), Ok(10000..=2147483647)))
    {
        return (64, String::new());
    }
    if verb == "sysctl-write" && !a.iter().all(|s| safe_pair(s)) {
        return (64, String::new());
    }
    if verb == "settings" && invoke_key_invalid(a[1]) {
        return (64, String::new());
    }
    let before = match originals(path) {
        Ok(b) => b,
        Err(_) => return (1, "backup failed".into()),
    };
    if capture(path, verb, a).is_err() {
        return (1, "backup failed".into());
    }
    let live = verb == "ipv6" && a == ["off", "live"];
    if live && persist(&path.with_extension("apn"), "pending").is_err() {
        return (1, "backup failed".into());
    }
    let result = run(verb, a);
    if live && restored(verb, &result) && persist(&path.with_extension("apn"), "complete").is_err()
    {
        return (1, "backup failed".into());
    }
    let (code, out) = &result;
    let no_change = match verb {
        "wifi" => {
            *code != 0
                || out.to_ascii_lowercase().contains("unknown command")
                || out.to_ascii_lowercase().contains("not supported")
        }
        "nic" => out.starts_with("RESULT 0 "),
        "wifips" => out == "SKIP" || out.starts_with("REJECTED "),
        "irq" | "rtboost" => out.lines().any(|s| {
            s.strip_prefix("RESULT ").is_some_and(|r| {
                let mut f = r.split_whitespace();
                f.next() == f.next()
            })
        }),
        "tc" => ["MQROOT", "NOTSHAPABLE", "NOIFACE"]
            .iter()
            .any(|s| out.starts_with(s)),
        "ipv6" => out == "IPV6ONLY",
        _ => false,
    } || out == "UNSUPPORTED";
    if verb == "sysctl-write" && !out.is_empty() && !no_change {
        let Ok(mut actions) = originals(path) else {
            return (1, "backup failed".into());
        };
        clear_misses(&mut actions, &before, a, out);
        if persist(&path.with_extension("undo"), &Value::Map(actions).json()).is_err() {
            return (1, "backup failed".into());
        }
    }
    if no_change && persist(&path.with_extension("undo"), &Value::Map(before).json()).is_err() {
        return (1, "backup failed".into());
    }
    result
}

fn ipv6_completed_count(summary: &str) -> Option<usize> {
    let mut fields = summary.split_whitespace();
    if fields.next()? != "RESULT" || fields.next()? != "0" {
        return None;
    }
    let count = fields.next()?.parse().ok()?;
    (count >= 3 && fields.next().is_none()).then_some(count)
}

fn restored(verb: &str, result: &ResultLine) -> bool {
    if result.0 != 0 {
        return false;
    }
    if verb == "ipv6" {
        let summary = result
            .1
            .strip_prefix("CYCLE_SKIPPED\n")
            .unwrap_or(&result.1);
        return ipv6_completed_count(summary).is_some();
    }
    if verb == "tclear" {
        let mut fields = result.1.split_whitespace();
        return fields.next() == Some("CLEARED")
            && fields.next().is_some_and(|v| v.parse::<usize>().is_ok())
            && fields.next() == Some("VERIFIED")
            && fields.next().is_none();
    }
    for line in result.1.lines() {
        let words: Vec<_> = line.split_whitespace().collect();
        match words.as_slice() {
            ["APACTIVE" | "APUNKNOWN" | "MISS" | "REJECTED" | "UNSUPPORTED" | "BACKUP_FAILED", ..] => {
                return false
            }
            ["RESULT", ok, total, ..] if verb == "nic" => return ok == total,
            ["RESULT" | "RESTORE_FAILED", failed, ..] if *failed != "0" => return false,
            _ => (),
        }
    }
    true
}

fn apn_phase(path: &Path) -> io::Result<String> {
    let phase = match fs::read_to_string(path.with_extension("apn")) {
        Ok(data) => data,
        Err(e) if e.kind() == io::ErrorKind::NotFound => String::new(),
        Err(e) => return Err(e),
    };
    let backup = path.with_file_name("apn_backup");
    match crate::util::read_backup(backup.to_str().ok_or_else(invalid)?)? {
        Some(body) if crate::ipv6::valid_backup(&body) => Ok(phase),
        None if phase.is_empty() || phase == "pending" => Ok(String::new()),
        _ => Err(invalid()),
    }
}

fn recover_journal(path: &Path) -> io::Result<()> {
    undo_actions(path, |_| true)
}
fn undo_actions(path: &Path, select: impl Fn(&str) -> bool) -> io::Result<()> {
    undo_with(path, select, invoke)
}
fn undo_with(
    path: &Path,
    select: impl Fn(&str) -> bool,
    run: impl Fn(&str, &[&str]) -> ResultLine,
) -> io::Result<()> {
    if backup::conflict(path) {
        return Err(invalid());
    }
    let mut actions = originals(path)?;
    actions.retain(|key, value| {
        if !select(key) {
            return true;
        }
        if key.starts_with("/sys/class/net/") && !Path::new(key).exists() {
            return false;
        }
        let Value::List(words) = value else {
            return true;
        };
        let Some((verb, args)) = words.split_first() else {
            return true;
        };
        if verb == "queue" {
            return !queue_key(key) || args.len() != 1 || !crate::util::write_sys(key, &args[0]);
        }
        if verb == "hwtweak" {
            return true;
        }
        let wire = format!("{verb} {{\"args\":{}}}", Value::List(args.to_vec()).json());
        if parse_cmd(&wire).is_none() {
            return true;
        }
        if verb == "ipv6" {
            if apn_phase(path).is_err() {
                return true;
            }
            if path.with_file_name("apn_backup").exists()
                && persist(&path.with_extension("apn"), "restoring").is_err()
            {
                return true;
            }
        }
        let result = run(verb, &args.iter().map(String::as_str).collect::<Vec<_>>());
        if !restored(verb, &result) {
            return true;
        }
        if verb == "settings"
            && matches!(key.as_str(), "private_dns_mode" | "private_dns_specifier")
        {
            let (exit, actual) = run("settings", &["get", key]);
            return exit != 0 || actual.trim() != args.get(2).map(String::as_str).unwrap_or("null");
        }
        false
    });
    let failed = actions.keys().any(|key| select(key));
    persist(&path.with_extension("undo"), &Value::Map(actions).json())?;
    if failed {
        return Err(invalid());
    }
    Ok(())
}

fn profile(class: &str, foreground: bool, rate: u64, downloading: bool) -> &str {
    if foreground && class != "streaming" && rate >= if downloading { 625000 } else { 1250000 } {
        "download"
    } else {
        class
    }
}

#[cfg(any(unix, test))]
#[path = "daemon/runtime.rs"]
mod runtime;
#[cfg(unix)]
pub use runtime::run;
#[cfg(all(unix, test))]
use runtime::session;

#[cfg(test)]
mod tests {
    use super::*;
    use policy::{Action, Observation, Policy};

    fn setup(json: &str) -> Settings {
        let mut s = Settings::from_legacy(&Object::new()).unwrap();
        s.patch(&Parser(json).object().unwrap()).unwrap();
        s
    }

    #[test]
    fn tclear_requires_verified_report_before_retiring_journal() {
        let dir = crate::util::tests::scratch("tc-verify");
        let path = dir.join("config.json");
        capture(&path, "tc", &["game"]).unwrap();
        for report in ["CLEARED 0", "DEFERRED", "MISS", "CLEARED 1\nMISS"] {
            assert!(undo_with(
                &path,
                |_| true,
                |verb, _| {
                    assert_eq!(verb, "tclear");
                    (0, report.into())
                }
            )
            .is_err());
            assert!(originals(&path).unwrap().contains_key("tc"));
        }
        undo_with(&path, |_| true, |_, _| (0, "CLEARED 0 VERIFIED".into())).unwrap();
        assert!(originals(&path).unwrap().is_empty());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn recovery_never_depends_on_reading_preferences() {
        let dir = crate::util::tests::scratch("unreadable-preferences");
        let path = dir.join("config.json");
        fs::write(&path, "{damaged").unwrap();
        recover_journal(&path).unwrap();
        assert_eq!(fs::read_to_string(&path).unwrap(), "{damaged");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn live_ipv6_deadline_cannot_interrupt_airplane_restore() {
        let elapsed = std::cell::Cell::new(0);
        let iw =
            crate::tweaks::probe_iw(Some((0, "Interface wlan0\n type managed".into())), vec![]);
        let mut calls = vec![];
        let result = supervised_ipv6(
            "off",
            |args, seconds| {
                assert_eq!(args, ["ipv6", "off", "live", "--defer-reattach"]);
                assert_eq!(seconds, 90);
                elapsed.set(89999);
                (0, "REATTACH\nRESULT 0 5".into())
            },
            || {
                crate::ipv6::reattach(
                    0,
                    iw.as_ref(),
                    |mode| {
                        calls.push((mode, elapsed.get()));
                        0
                    },
                    |d| elapsed.set(elapsed.get() + d.as_millis()),
                )
            },
        );
        assert_eq!(calls, [("enable", 89999), ("disable", 90999)]);
        assert!(restored("ipv6", &result));
        for exit in [124, 1] {
            let failed = supervised_ipv6(
                "on",
                |_, _| (exit, "REATTACH\nRESULT 0 5".into()),
                || panic!(),
            );
            assert!(!restored("ipv6", &failed));
        }
    }

    #[test]
    fn skipped_airplane_cycle_completes_apply_and_undo() {
        let dir = crate::util::tests::scratch("skipped-cycle");
        let path = dir.join("config.json");
        assert!(crate::util::write_backup(
            dir.join("apn_backup").to_str().unwrap(),
            "Row: 0 _id=11, protocol=IPV4V6, roaming_protocol=IP"
        ));
        let reply = || supervised_ipv6("off", |_, _| (0, "REATTACH\nRESULT 0 4".into()), || (0, 0));
        assert_eq!(reply().1, "CYCLE_SKIPPED\nRESULT 0 4");
        tracked_with(&path, "ipv6", &["off", "live"], |_, _| reply());
        assert_eq!(apply::ipv6_scope(&path).unwrap(), "boot");
        undo_with(
            &path,
            |_| true,
            |verb, args| {
                assert_eq!((verb, args), ("ipv6", &["on", "live"][..]));
                reply()
            },
        )
        .unwrap();
        assert!(!originals(&path).unwrap().contains_key("ipv6"));
        for out in [
            "CYCLE_SKIPPED\nRESULT 1 4",
            "CYCLE_SKIPPED\nAPACTIVE\nRESULT 0 4",
            "MISS AIRPLANE_RESTORE\nRESULT 0 4",
        ] {
            assert!(!restored("ipv6", &(0, out.into())));
        }
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn live_ipv6_requires_confirmed_completion_and_retries_interruption() {
        let dir = crate::util::tests::scratch("live-completion");
        let path = dir.join("config.json");
        let backup = dir.join("apn_backup");
        let rows = "Row: 0 _id=11, protocol=IPV4V6, roaming_protocol=IP\nRow: 1 _id=12, protocol=IP, roaming_protocol=IPV4V6";
        assert!(crate::util::write_backup(backup.to_str().unwrap(), rows));
        for reply in [(124, ""), (1, "MISS APN 12\nRESULT 1 5"), (0, "RESULT 0 5")] {
            assert_eq!(apply::ipv6_scope(&path).unwrap(), "live");
            tracked_with(&path, "ipv6", &["off", "live"], |_, _| {
                (reply.0, reply.1.into())
            });
        }
        assert_eq!(apply::ipv6_scope(&path).unwrap(), "boot");
        fs::write(&backup, "truncated").unwrap();
        assert!(apply::ipv6_scope(&path).is_err());
        fs::remove_file(&backup).unwrap();
        assert!(undo_with(&path, |_| true, |_, _| (0, "RESULT 0 3".into())).is_err());
        assert!(originals(&path).unwrap().contains_key("ipv6"));
        assert!(crate::util::write_backup(backup.to_str().unwrap(), rows));
        for probe in [
            crate::tweaks::probe_iw(None, vec!["ap0".into()]),
            crate::tweaks::probe_iw(None, vec!["swlan0".into()]),
            crate::tweaks::probe_iw(Some((124, String::new())), vec![]),
        ] {
            assert!(undo_with(
                &path,
                |_| true,
                |verb, args| {
                    assert_eq!(verb, "ipv6");
                    (
                        crate::ipv6::ipv6_with_probe(args, probe.as_ref()),
                        String::new(),
                    )
                }
            )
            .is_err());
            assert!(originals(&path).unwrap().contains_key("ipv6"));
        }
        assert_eq!(apply::ipv6_scope(&path).unwrap(), "live");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn dns_control_words_are_valid_hostnames() {
        for host in ["defer", "off"] {
            let s = setup(&format!(r#"{{"dnsManual":"{host}"}}"#));
            let mut p = Policy::default();
            let blocked = p.step(0, &s, &Observation::default());
            p.ack(&blocked, &[]);
            let safe = Observation {
                hotspot: Some(false),
                screen: true,
                ..Default::default()
            };
            let retry = p.step(60000, &s, &safe);
            assert!(retry.iter().any(|a| a.id == "dns" && a.value == host));
        }
    }

    #[test]
    fn guarded_actions_are_visible_until_safe() {
        let mut p = Policy::default();
        let s = setup(r#"{"tc":true,"nic":true,"wifips":true,"dnsManual":"resolver.test"}"#);
        let mut o = Observation {
            iface: "wlan0".into(),
            vpn: true,
            screen: true,
            ..Default::default()
        };
        let list = p.step(0, &s, &o);
        let deferred: Vec<_> = list.into_iter().filter(|a| a.value == "defer:").collect();
        let report = apply::reconcile(Path::new("unused"), &deferred);
        for id in ["dns", "tc", "nic", "wifips"] {
            assert!(report.skipped.iter().any(|v| v == id), "{id}");
        }
        p.ack(&deferred, &[]);
        o.hotspot = Some(false);
        o.vpn = false;
        let retry = p.step(60000, &s, &o);
        for id in ["dns", "tc", "nic", "wifips"] {
            assert!(retry.iter().any(|a| a.id == id && a.value != "defer:"));
        }
    }

    #[test]
    fn legacy_dns_labels_and_bad_fields_do_not_block_migration() {
        let old = Parser(r#"{"smartauto":{"tweaks":{"dnsWifi":"resolver","dnsMobile":"broken hostname","nic":true}}}"#).object().unwrap();
        let s = Settings::from_legacy(&old).unwrap();
        assert!(s.on("nic"));
        assert_eq!(s.text("dnsWifi"), "resolver");
        assert_eq!(s.text("dnsMobile"), "default");
    }

    #[test]
    fn smart_auto_parity() {
        let s = setup(r#"{"auto":true}"#);
        let mut p = Policy::default();
        let mut o = Observation {
            iface: "wlan0".into(),
            foreground: "org.example".into(),
            rx: Some(0),
            screen: true,
            ..Default::default()
        };
        p.step(0, &s, &o);
        o.rx = Some(6_250_000);
        p.step(5000, &s, &o);
        assert_ne!(p.activity, "download");
        o.rx = Some(12_500_000);
        p.step(10000, &s, &o);
        assert_eq!(p.activity, "download");
        o.foreground = "com.google.youtube".into();
        p.step(11000, &s, &o);
        p.step(16000, &s, &o);
        assert_eq!(p.activity, "streaming");
        assert_eq!(policy::classify("net.music.test", Some(0), true), "game");
        assert_eq!(policy::classify("org.example", Some(4), true), "social");
        assert_eq!(policy::classify("org.example", None, true), "browsing");
        o.screen = false;
        assert!(p.step(21000, &s, &o).is_empty());
        assert_eq!(p.interval, 300_000);
        o.screen = true;
        o.foreground = "org.example".into();
        p.step(120000, &s, &o);
        p.step(125000, &s, &o);
        assert_eq!(p.activity, "default");
    }

    #[test]
    fn all_toggles_reconcile() {
        let mut p = Policy::default();
        let mut s = setup(r#"{"preset":"game"}"#);
        let mut o = Observation {
            iface: "wlan0".into(),
            screen: true,
            hotspot: Some(false),
            vpn: false,
            score: Some(88),
            ..Default::default()
        };
        for on in [true, false] {
            s.patch(
                &archconfig::TOGGLES
                    .iter()
                    .map(|k| (k.to_string(), Value::Bool(on)))
                    .collect(),
            )
            .unwrap();
            let list = p.step(0, &s, &o);
            for key in archconfig::TOGGLES {
                assert!(
                    list.iter().any(|a| a.id == key && (a.value != "off") == on),
                    "{key} {on}"
                );
            }
            p.ack(&list, &[]);
        }
        assert!(p.step(30000, &s, &o).is_empty());
        for (vpn, ap) in [(true, Some(false)), (false, Some(true)), (false, None)] {
            o.vpn = vpn;
            o.hotspot = ap;
            assert!(!Policy::default()
                .step(0, &s, &o)
                .iter()
                .any(|a| a.id == "link"));
        }
        let old = vec!["isolate:10000".to_string(), "mark:10003".to_string()];
        assert_eq!(
            apply::obsolete(&old, &["mark:10003".into()]),
            ["isolate:10000"]
        );
    }

    #[test]
    fn dns_restore_verifies_readback_and_keeps_original_on_error() {
        let path = std::env::temp_dir().join(format!("dns-check-{}.json", std::process::id()));
        let original =
            Parser(r#"{"private_dns_mode":"off","private_dns_specifier":"old.example"}"#)
                .object()
                .unwrap();
        backup::import(&path, &original).unwrap();
        assert!(undo_with(&path, |_| true, |_, _| (0, "null".into())).is_err());
        assert_eq!(originals(&path).unwrap().len(), 2);
        undo_with(
            &path,
            |_| true,
            |_, a| {
                (
                    0,
                    if a[1] == "private_dns_mode" {
                        "off"
                    } else {
                        "old.example"
                    }
                    .into(),
                )
            },
        )
        .unwrap();
        assert!(originals(&path).unwrap().is_empty());
        for ext in ["undo", "legacy"] {
            let _ = fs::remove_file(path.with_extension(ext));
        }
    }
    #[test]
    fn migrated_kernel_limits_and_driver_responses() {
        assert_eq!(apply::conntrack_limit(None), None);
        assert_eq!(apply::conntrack_limit(Some("0")), None);
        assert_eq!(apply::conntrack_limit(Some("2147483646")), Some(2147483647));
        assert_eq!(apply::conntrack_limit(Some("1024")), Some(65536));
        assert_eq!(apply::conntrack_limit(Some("50000")), Some(100000));
        assert!(apply::driver_skipped("tc", &(0, "MQROOT wlan0".into())));
        assert!(!apply::driver_skipped("tc", &(1, "QDISCFAIL".into())));
        for verb in ["ipv6", "ipv6opt", "sysctl-write", "firewall"] {
            assert!(!restored(verb, &(1, "".into())));
        }
        assert!(!archconfig::hostname("192.168.0.1"));
    }
    #[test]
    fn restore_deferred() {
        let path = std::env::temp_dir().join(format!("defer-{}.json", std::process::id()));
        capture(&path, "ipv6", &["off", "live"]).unwrap();
        assert!(undo_with(&path, |_| true, |_, _| (0, "APACTIVE\nRESULT 0 3".into())).is_err());
        assert!(originals(&path).unwrap().contains_key("ipv6"));
        fs::remove_file(path.with_extension("undo")).unwrap();
        let mut p = Policy::default();
        p.ack(&[Action::new("nic", "on")], &["nic".into()]);
        assert!(p
            .step(0, &setup(r#"{"nic":true}"#), &Observation::default())
            .iter()
            .any(|a| a.id == "nic"));
    }

    #[test]
    fn legacy_and_defaults() {
        let fresh = Settings::from_legacy(&Object::new()).unwrap();
        assert!(!fresh.has_preferences);
        let old = Parser(r#"{"res":true,"smartauto":{"saved":true,"tweaks":{"preset":"game","game":["bad"],"nic":true}}}"#).object().unwrap();
        let mut s = Settings::from_legacy(&old).unwrap();
        assert!(s.has_preferences && s.on("auto") && s.on("nic"));
        assert!(!s.values.contains_key("game"));
        assert_eq!(presets::row("browsing"), presets::row("social"));
        for id in [
            "default",
            "game",
            "download",
            "streaming",
            "social",
            "browsing",
            "outdoor",
        ] {
            assert_eq!(presets::row(id).unwrap().len(), 25);
        }
        assert!(s
            .patch(&Parser(r#"{"preset":"bogus"}"#).object().unwrap())
            .is_err());
        assert!(s
            .patch(
                &Parser(r#"{"game":["/proc/sys/net/test=1"]}"#)
                    .object()
                    .unwrap()
            )
            .is_err());
    }

    #[test]
    fn boot_paused() {
        let mut s = Settings::from_legacy(
            &Parser(r#"{"res":false,"smartauto":{"saved":true}}"#)
                .object()
                .unwrap(),
        )
        .unwrap();
        let mut session = Activation::boot(&s);
        s.patch(&Parser(r#"{"preset":"game"}"#).object().unwrap())
            .unwrap();
        assert!(!session.active);
        session.apply_now();
        assert!(session.active);
        assert!(!Activation::boot(&s).active);
    }

    #[test]
    fn originals_survive_replay() {
        let dir = std::env::temp_dir().join(format!("import-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("config.json");
        let prefs = r#"{"res":true}"#;
        persist(&path, prefs).unwrap();
        let data = Parser(
            r#"{"private_dns_mode":"off","/proc/sys/net/ipv4/tcp_congestion_control":"reno"}"#,
        )
        .object()
        .unwrap();
        backup::import(&path, &data).unwrap();
        let once = originals(&path).unwrap();
        assert_eq!(once.len(), 2);
        backup::import(&path, &data).unwrap();
        assert_eq!(once, originals(&path).unwrap());
        assert_eq!(fs::read_to_string(&path).unwrap(), prefs);
        assert!(backup::import(
            &path,
            &Parser(r#"{"/proc/sys/net/bad":"1"}"#).object().unwrap()
        )
        .is_err());
        assert!(backup::import(
            &path,
            &Parser(r#"{"private_dns_mode":"opportunistic"}"#)
                .object()
                .unwrap()
        )
        .is_err());
        assert!(backup::conflict(&path));
        assert_eq!(once, originals(&path).unwrap());
        assert!(!load_settings(&path, "first").unwrap().running);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn legacy_snapshots_register_before_any_new_write() {
        let dir = std::env::temp_dir().join(format!("migration-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("config.json");
        let old = dir.join("pingpimp_apn_backup");
        let row = "Row: 0 _id=19, protocol=IPV4V6, roaming_protocol=IP";
        fs::write(&old, row).unwrap();
        fs::write(
            dir.join("pingpimp_ipv6opt_backup"),
            "/proc/sys/net/ipv6/neigh/default/gc_thresh1=200",
        )
        .unwrap();
        migrate(&path, &dir).unwrap();
        assert_eq!(fs::read_to_string(dir.join("apn_backup")).unwrap(), row);
        assert!(!old.exists());
        let undo = originals(&path).unwrap();
        assert!(undo.contains_key("ipv6") && undo.contains_key("ipv6opt"));
        fs::write(&old, "corrupt").unwrap();
        assert!(migrate(&path, &dir).is_err());
        assert_eq!(fs::read_to_string(dir.join("apn_backup")).unwrap(), row);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn restore_preserves_deferred_and_partial_actions() {
        for (verb, output) in [
            ("ipv6", ""),
            ("ipv6", "RESULT 0"),
            ("ipv6", "APACTIVE\nRESULT 0 3"),
            ("irq", "RESULT 1 3 ff"),
            ("ksoft", "RESULT 1"),
            ("nic", "RESULT 1 2"),
            ("sysctl-write", "MISS /proc/sys/net/core/netdev_budget"),
            ("hwtweak", "RESTORE_FAILED 1"),
        ] {
            assert!(!restored(verb, &(0, output.into())), "{verb}");
        }
        assert!(restored("ipv6", &(0, "RESULT 0 4".into())));
        assert!(restored("nic", &(0, "RESULT 2 2".into())));
    }

    #[test]
    fn failed_wifi_attempt_does_not_create_obligation_or_erase_older_one() {
        let path = std::env::temp_dir().join(format!("wifi-{}.json", std::process::id()));
        let args = ["force-low-latency-mode", "enabled"];
        let unsupported = |_: &str, _: &[&str]| (1, "Unknown command".into());
        tracked_with(&path, "wifi", &args, unsupported);
        assert!(originals(&path).unwrap().is_empty());
        tracked_with(&path, "wifi", &args, |_, _| (255, String::new()));
        assert!(originals(&path).unwrap().is_empty());
        capture(&path, "wifi", &args).unwrap();
        tracked_with(&path, "wifi", &args, unsupported);
        assert!(originals(&path).unwrap().contains_key(args[0]));
        fs::remove_file(path.with_extension("undo")).unwrap();
    }

    #[test]
    fn sysctl_misses_keep_previous_and_successful_snapshots() {
        let mut before = Object::new();
        let old = "/proc/sys/net/core/rmem_max";
        let failed = "/proc/sys/net/core/wmem_max";
        let changed = "/proc/sys/net/core/netdev_budget";
        remember(&mut before, old, &["sysctl-write", &format!("{old}=1")]);
        let mut actions = before.clone();
        for key in [failed, changed] {
            remember(&mut actions, key, &["sysctl-write", &format!("{key}=2")]);
        }
        let pairs = [
            format!("{old}=3"),
            format!("{failed}=3"),
            format!("{changed}=3"),
        ];
        clear_misses(
            &mut actions,
            &before,
            &pairs.each_ref().map(String::as_str),
            &format!("MISS {old}\nMISS {failed}"),
        );
        assert!(actions.contains_key(old) && actions.contains_key(changed));
        assert!(!actions.contains_key(failed));
    }

    #[test]
    fn queue_restore_only_tracks_successful_changes_once() {
        let path = std::env::temp_dir().join(format!("queue-{}.json", std::process::id()));
        let rx = "/sys/class/net/wlan0/queues/rx-1/rps_cpus";
        let tx = "/sys/class/net/wlan0/queues/tx-1/xps_cpus";
        assert!(!queue_write(&path, tx, "ff", Some("03"), |_, _| false));
        assert!(queue_write(&path, rx, "ff", Some("03"), |_, _| true));
        assert!(queue_write(&path, rx, "1f", Some("ff"), |_, _| true));
        let undo = originals(&path).unwrap();
        assert_eq!(undo.len(), 1);
        assert_eq!(undo[rx], Value::List(vec!["queue".into(), "03".into()]));
        fs::remove_file(path.with_extension("undo")).unwrap();
    }

    #[test]
    fn remote_is_feature_only_and_paused_reconnect() {
        use protocol::*;
        let dir = std::env::temp_dir().join(format!("v3-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("config.json");
        let _ = fs::remove_file(&path);
        let mut s = State::open(&path, load_settings(&path, "one").unwrap());
        let original = s.cfg.encode();
        for cmd in [
            "tuning",
            "sysctl-write",
            "restore-dns",
            "settings",
            "firewall",
            "sh",
            "daemon",
            "shutdown",
            "softap",
        ] {
            assert!(dispatch(&format!("REQ 77 {cmd} {{}}"), &mut s).starts_with("RES 77 127 "));
        }
        for cmd in [
            "config {",
            "apply {\"args\":[]}",
            "config {\"set\":{\"apps\":{}}}",
            "diagnostic {\"name\":\"shell\"}",
        ] {
            assert!(dispatch(&format!("REQ 77 {cmd}"), &mut s).starts_with("RES 77 64 "));
        }
        assert_eq!(original, s.cfg.encode());
        assert!(dispatch("REQ 5 config {\"set\":{\"res\":true}}", &mut s).starts_with("RES 5 0 "));
        assert!(dispatch("REQ 6 status {}", &mut s).contains("\"active\":false"));
        assert!(!load_settings(&path, "one").unwrap().running);
        assert!(dispatch("REQ 7 apply {}", &mut s).contains("\"active\":true"));
        assert!(load_settings(&path, "one").unwrap().running);
        assert!(dispatch("REQ 8 restore {}", &mut s).starts_with("RES 8 0 "));
        assert!(!load_settings(&path, "two").unwrap().running);
        assert!(fs::read_to_string(dir.join("pingpimp.log"))
            .unwrap()
            .contains("apply | SUCCESS\n"));
        fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn identity_requires_uid_and_hash() {
        let pin = "a".repeat(64);
        assert!(identity(
            10001,
            "package:org.pingpimp uid:10001",
            &pin,
            &pin
        ));
        assert!(!identity(
            10002,
            "package:org.pingpimp uid:10001",
            &pin,
            &pin
        ));
        assert!(!identity(
            10001,
            "package:org.pingpimp uid:10001",
            &pin,
            &"b".repeat(64)
        ));
    }

    #[test]
    fn sysctl_restore_accepts_tab_separated_kernel_values() {
        let cmd =
            parse_cmd(r#"sysctl-write {"args":["/proc/sys/net/ipv4/tcp_rmem=4096\t8192\t12345"]}"#)
                .unwrap();
        assert!(safe_pair(&cmd.args[0]));
        assert_eq!(cmd.args[0], "/proc/sys/net/ipv4/tcp_rmem=4096\t8192\t12345");
    }

    #[test]
    fn background_profiles_follow_rate_and_foreground() {
        assert_eq!(profile("game", true, 1_250_000, false), "download");
        assert_eq!(profile("social", true, 650_000, true), "download");
        assert_eq!(profile("streaming", true, 2_000_000, true), "streaming");
        assert_eq!(profile("default", false, 2_000_000, true), "default");
    }

    #[test]
    fn undo_keeps_first_original_and_rejects_unsafe_writes() {
        let mut actions = Object::new();
        remember(&mut actions, "nic", &["nic", "on"]);
        remember(&mut actions, "nic", &["nic", "off"]);
        assert_eq!(actions["nic"], Value::List(vec!["nic".into(), "on".into()]));
        assert!(!safe_pair("/proc/sys/net/../../other=1"));
        assert!(safe_pair("/proc/sys/net/ipv4/tcp_mem=123 456 789"));
    }

    #[test]
    fn bounded_protocol_requires_handshake_and_complete_lines() {
        let mut input = &b"HELLO 3 12.15.1 {}\nREQ 88 ping {}\nREQ 89 incomplete"[..];
        assert!(!hello("HELLO 2 12.15.0 {}"));
        assert!(hello(&frame(&mut input).unwrap()));
        assert!(!hello("HELLO 1 12.15.0 {}"));
        assert!(!hello("REQ 1 ping {}"));
        assert_eq!(frame(&mut input).unwrap(), "REQ 88 ping {}");
        assert!(frame(&mut input).is_err());
        assert!(frame(&mut vec![b'x'; 65537].as_slice()).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn socketpair_hello_and_ping() {
        use std::os::unix::net::UnixStream;
        let (mut app, daemon) = UnixStream::pair().unwrap();
        app.write_all(b"HELLO 3 12.15.1 {}\nREQ 8 ping {}\n")
            .unwrap();
        app.shutdown(std::net::Shutdown::Write).unwrap();
        let (tx, _rx) = std::sync::mpsc::sync_channel(1);
        let _ = session(daemon, &tx, &tx, &Default::default());
        let mut reader = io::BufReader::new(app);
        assert!(hello(&frame(&mut reader).unwrap()));
        assert!(frame(&mut reader).unwrap().starts_with("RES 8 0 "));
    }

    #[test]
    fn command_contract() {
        for line in [
            "selftest",
            "fg",
            "fg org.pingpimp",
            "snapshot",
            "settle",
            "qdisc",
            "nic off",
            "wifips on",
            "hwtweak",
            "hwtweak restore",
            "tc game 1000 1024",
            "tclear",
            "ifstat wlan0",
            "wifilink wlan0",
            "setlink wlan0 mtu 1400",
            "ksoft boost",
            "rtboost restore",
            "irq pin",
            "ipv6 on live",
            "ipv6opt off",
            "ipv6check",
            "sysctl-read /proc/sys/net/a /proc/sys/net/b",
            "sysctl-write /proc/sys/net/a=1",
            "retrans",
            "bincheck",
            "bootmisc",
            "route",
            "routedetails",
            "getprop gsm.sim.operator.numeric",
            "softap",
            "health 4 2000 1.1.1.1",
            "mtu-search",
            "ping",
            "status",
            "restore",
            "uninstall",
        ] {
            let mut words = line.split_whitespace();
            let verb = words.next().unwrap();
            let args: Vec<_> = words.collect();
            let wire = format!("{verb} {{\"args\":{args:?}}}");
            let parsed = parse_cmd(&wire).unwrap_or_else(|| panic!("{wire}"));
            assert_eq!(parsed.verb, verb);
            assert_eq!(parsed.args, args);
        }
        assert!(parse_cmd("ping").is_some());
        assert!(parse_cmd(r#"config {"set":{"tcp":true}}"#).is_some());
    }

    #[test]
    fn reject_malformed_requests() {
        for line in [
            "",
            "daemon",
            "shutdown",
            "exec {}",
            "ping {}x",
            "ping {,}",
            "ping {\"args\":[],}",
            "ping {\"args\":[],\"args\":[]}",
            "ping {\"args\":[1]}",
            "ping {\"args\":[\"x\"]}",
            "sysctl-write",
            "tc {}",
            "setlink {}",
            "nic {}",
            "health {}",
            "config {}",
            "config {\"set\":true}",
            "config {\"set\":{\"tcp\":tru}}",
            "ping\nshutdown",
        ] {
            assert_eq!(parse_cmd(line), None, "{line}");
        }
    }
}
