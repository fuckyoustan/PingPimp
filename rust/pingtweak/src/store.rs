//! On-disk state of the daemon: user config, original-value backups, log and status.
//! Every value that can later reach a root shell is validated here.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io::Write;
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::path::{Path, PathBuf};

pub const DATA_DIR: &str = "/data/adb/pingpimp";
const LOG_LINES: usize = 300;

pub const PRESETS: [&str; 7] = ["default", "game", "download", "streaming", "social", "browsing", "outdoor"];
pub const IPV6_MODES: [&str; 3] = ["system", "optimize", "disable"];
pub const TOGGLES: [&str; 8] = ["net_state", "saver", "nic", "irq", "ksoft", "wifips", "conntrack", "tc"];

pub fn valid_package(s: &str) -> bool {
    !s.is_empty() && s.len() <= 255 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_')
}

pub fn valid_host(s: &str) -> bool {
    s.len() <= 253
        && s.contains('.')
        && s.split('.').all(|l| {
            !l.is_empty()
                && !l.starts_with('-')
                && !l.ends_with('-')
                && l.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
        })
}

fn valid_algo(s: &str) -> bool {
    s.len() <= 16 && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_')
}

#[derive(Clone, Debug, PartialEq)]
pub struct Config {
    pub preset: String,
    pub auto: bool,
    pub ipv6: String,
    /** Empty = kernel default. */
    pub tcp: String,
    pub dns_manual: String,
    pub dns_wifi: String,
    pub dns_mobile: String,
    pub toggles: BTreeSet<String>,
    pub isolated: BTreeSet<String>,
    pub boosted: BTreeSet<String>,
    pub boot_apply: bool,
    /** Post a notification naming the auto mode profile. */
    pub notify: bool,
}

impl Default for Config {
    fn default() -> Self {
        Config {
            preset: "default".into(),
            auto: false,
            ipv6: "system".into(),
            tcp: String::new(),
            dns_manual: "default".into(),
            dns_wifi: "default".into(),
            dns_mobile: "default".into(),
            toggles: BTreeSet::new(),
            isolated: BTreeSet::new(),
            boosted: BTreeSet::new(),
            boot_apply: true,
            notify: false,
        }
    }
}

fn parse_bool(v: &str) -> Result<bool, String> {
    match v {
        "1" | "true" | "on" => Ok(true),
        "0" | "false" | "off" => Ok(false),
        _ => Err(format!("not a boolean: {v}")),
    }
}

fn packages(v: &str) -> Result<BTreeSet<String>, String> {
    v.split(',')
        .filter(|p| !p.is_empty())
        .map(|p| if valid_package(p) { Ok(p.to_string()) } else { Err(format!("bad package: {p}")) })
        .collect()
}

impl Config {
    pub fn set(&mut self, key: &str, value: &str) -> Result<(), String> {
        let one_of = |list: &[&str]| {
            if list.contains(&value) { Ok(value.to_string()) } else { Err(format!("bad {key}: {value}")) }
        };
        let dns = || {
            if value == "default" || valid_host(value) { Ok(value.to_string()) } else { Err(format!("bad host: {value}")) }
        };
        match key {
            "preset" => self.preset = one_of(&PRESETS)?,
            "auto" => self.auto = parse_bool(value)?,
            "ipv6" => self.ipv6 = one_of(&IPV6_MODES)?,
            "tcp" if valid_algo(value) => self.tcp = value.into(),
            "dns_manual" => self.dns_manual = dns()?,
            "dns_wifi" => self.dns_wifi = dns()?,
            "dns_mobile" => self.dns_mobile = dns()?,
            "isolated" => self.isolated = packages(value)?,
            "boosted" => self.boosted = packages(value)?,
            "boot_apply" => self.boot_apply = parse_bool(value)?,
            "notify" => self.notify = parse_bool(value)?,
            _ => {
                let Some(t) = key.strip_prefix("t_").filter(|t| TOGGLES.contains(t)) else {
                    return Err(format!("unknown key or bad value: {key}"));
                };
                if parse_bool(value)? {
                    self.toggles.insert(t.into());
                } else {
                    self.toggles.remove(t);
                }
            }
        }
        Ok(())
    }

    pub fn on(&self, toggle: &str) -> bool {
        self.toggles.contains(toggle)
    }

    pub fn pairs(&self) -> Vec<(String, String)> {
        let b = |v: bool| if v { "1" } else { "0" }.to_string();
        let join = |s: &BTreeSet<String>| s.iter().cloned().collect::<Vec<_>>().join(",");
        let mut out = vec![
            ("preset".to_string(), self.preset.clone()),
            ("auto".into(), b(self.auto)),
            ("ipv6".into(), self.ipv6.clone()),
            ("tcp".into(), self.tcp.clone()),
            ("dns_manual".into(), self.dns_manual.clone()),
            ("dns_wifi".into(), self.dns_wifi.clone()),
            ("dns_mobile".into(), self.dns_mobile.clone()),
            ("isolated".into(), join(&self.isolated)),
            ("boosted".into(), join(&self.boosted)),
            ("boot_apply".into(), b(self.boot_apply)),
            ("notify".into(), b(self.notify)),
        ];
        out.extend(TOGGLES.iter().map(|t| (format!("t_{t}"), b(self.on(t)))));
        out
    }

    /** Unknown or invalid lines keep the default: a damaged file must not stop the daemon. */
    pub fn parse(text: &str) -> Config {
        let mut c = Config::default();
        for (k, v) in parse_kv(text) {
            let _ = c.set(&k, &v);
        }
        c
    }
}

pub fn parse_kv(text: &str) -> BTreeMap<String, String> {
    text.lines()
        .filter_map(|l| l.split_once('='))
        .map(|(k, v)| (k.to_string(), v.to_string()))
        .collect()
}

#[derive(Clone)]
pub struct Store {
    pub dir: PathBuf,
}

impl Store {
    pub fn open(dir: impl Into<PathBuf>) -> std::io::Result<Store> {
        let dir = dir.into();
        fs::DirBuilder::new().recursive(true).mode(0o700).create(&dir)?;
        Ok(Store { dir })
    }

    pub fn path(&self, name: &str) -> PathBuf {
        self.dir.join(name)
    }

    pub fn read(&self, name: &str) -> String {
        fs::read_to_string(self.path(name)).unwrap_or_default()
    }

    /** Atomic replace: readers never see a half-written file. */
    pub fn write(&self, name: &str, body: &str) -> bool {
        let tmp = self.path(&format!("{name}.tmp{}", std::process::id()));
        let ok = write_new(&tmp, body).and_then(|_| fs::rename(&tmp, self.path(name))).is_ok();
        if !ok {
            let _ = fs::remove_file(&tmp);
        }
        ok
    }

    pub fn config(&self) -> Config {
        Config::parse(&self.read("config.conf"))
    }

    /** Read-modify-write under a file lock, so two remotes cannot drop each other's change. */
    pub fn update(&self, changes: &[(String, String)]) -> Result<(), String> {
        let _guard = self.lock("config.lock", true).ok_or("cannot lock config")?;
        let mut c = self.config();
        for (k, v) in changes {
            c.set(k, v)?;
        }
        let body: String = c.pairs().iter().map(|(k, v)| format!("{k}={v}\n")).collect();
        if self.write("config.conf", &body) { Ok(()) } else { Err("cannot save config".into()) }
    }

    pub fn lock(&self, name: &str, wait: bool) -> Option<fs::File> {
        use std::os::fd::AsRawFd;
        let f = fs::OpenOptions::new().create(true).append(true).mode(0o600).open(self.path(name)).ok()?;
        let flags = libc::LOCK_EX | if wait { 0 } else { libc::LOCK_NB };
        // SAFETY: flock on a descriptor this function owns.
        (unsafe { libc::flock(f.as_raw_fd(), flags) } == 0).then_some(f)
    }

    // --- runtime values: originals captured before the first change ---

    fn runtime_map(&self) -> BTreeMap<String, String> {
        parse_kv(&self.read("runtime.conf"))
    }

    pub fn get(&self, key: &str) -> Option<String> {
        self.runtime_map().remove(key)
    }

    pub fn put(&self, key: &str, value: Option<&str>) -> bool {
        let _guard = self.lock("runtime.lock", true);
        let mut map = self.runtime_map();
        match value {
            Some(v) => map.insert(key.into(), v.replace('\n', " ")),
            None => map.remove(key),
        };
        let body: String = map.iter().map(|(k, v)| format!("{k}={v}\n")).collect();
        self.write("runtime.conf", &body)
    }

    pub fn log(&self, status: &str, message: &str) {
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let old = self.read("log.txt");
        let mut lines: Vec<&str> = old.lines().collect();
        let line = format!("{now}|{status}|{}", message.replace('\n', " "));
        lines.push(&line);
        let start = lines.len().saturating_sub(LOG_LINES);
        self.write("log.txt", &(lines[start..].join("\n") + "\n"));
    }
}

fn write_new(path: &Path, body: &str) -> std::io::Result<()> {
    let _ = fs::remove_file(path);
    let mut f = fs::OpenOptions::new().write(true).create_new(true).mode(0o600).open(path)?;
    f.write_all(body.as_bytes())?;
    f.sync_all()
}

#[cfg(test)]
pub(crate) fn test_store(tag: &str) -> Store {
    let dir = std::env::temp_dir().join(format!("pingpimp-{tag}-{}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    Store::open(dir).unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_values_that_could_reach_a_shell() {
        let mut c = Config::default();
        for (k, v) in [
            ("dns_manual", "a.com'; reboot #"),
            ("isolated", "com.a,$(id)"),
            ("tcp", "bbr;id"),
            ("preset", "x"),
            ("t_bogus", "1"),
        ] {
            assert!(c.set(k, v).is_err(), "{k}={v}");
        }
        assert_eq!(c, Config::default());
    }

    #[test]
    fn config_roundtrips_through_the_file() {
        let s = test_store("cfg");
        let changes = [("preset", "game"), ("t_tc", "1"), ("isolated", "com.a,com.b"), ("tcp", "bbr")]
            .map(|(k, v)| (k.to_string(), v.to_string()));
        s.update(&changes).unwrap();
        let c = s.config();
        assert_eq!(c.preset, "game");
        assert!(c.on("tc"));
        assert_eq!(c.isolated.len(), 2);
        assert_eq!(c.tcp, "bbr");
    }

    #[test]
    fn a_bad_change_saves_nothing() {
        let s = test_store("atomic");
        let changes = [("preset", "game"), ("ipv6", "nope")].map(|(k, v)| (k.to_string(), v.to_string()));
        assert!(s.update(&changes).is_err());
        assert_eq!(s.config().preset, "default");
    }

    #[test]
    fn log_is_bounded() {
        let s = test_store("log");
        for i in 0..LOG_LINES + 5 {
            s.log("INFO", &i.to_string());
        }
        assert_eq!(s.read("log.txt").lines().count(), LOG_LINES);
    }
}
