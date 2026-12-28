//! Policy of every tweak (formerly KernelTuner, DnsController and AppFirewall in the app).
//! The kernel work itself stays in the engine subcommands, run through [`System`].

use std::collections::{BTreeMap, BTreeSet};

use crate::presets;
use crate::store::Store;

pub struct Out {
    pub ok: bool,
    pub text: String,
}

/** Seam to the device, so policy is testable on the build host. */
pub trait System {
    /** Runs one engine subcommand of this binary. */
    fn engine(&self, args: &[&str]) -> Out;
    /** Runs a root shell script. Only validated values may be interpolated. */
    fn sh(&self, script: &str) -> Out;
    fn read(&self, path: &str) -> Option<String>;
    fn list(&self, path: &str) -> Vec<String>;
}

const BOOST_MARK: &str = "0x40000000/0x40000000";
const TCP_PATH: &str = "/proc/sys/net/ipv4/tcp_congestion_control";
const CT_DIR: &str = "/proc/sys/net/netfilter";
const CT_FILES: [&str; 5] = [
    "nf_conntrack_max",
    "nf_conntrack_tcp_timeout_established",
    "nf_conntrack_tcp_timeout_time_wait",
    "nf_conntrack_udp_timeout",
    "nf_conntrack_udp_timeout_stream",
];

/** `RESULT a b` -> (a, b). */
fn result_counts(text: &str) -> Option<(u32, u32)> {
    let mut it = text.split("RESULT ").nth(1)?.split_whitespace();
    let a = it.next()?.parse().ok()?;
    Some((a, it.next().and_then(|v| v.parse().ok()).unwrap_or(0)))
}

pub struct Tuner<'a, S: System> {
    pub sys: &'a S,
    pub store: &'a Store,
}

impl<S: System> Tuner<'_, S> {
    fn log(&self, ok: bool, message: &str) {
        self.store.log(if ok { "OK" } else { "FAIL" }, message);
    }

    fn info(&self, message: &str) {
        self.store.log("INFO", message);
    }

    pub fn sysctls(&self, keys: &[&str]) -> BTreeMap<String, String> {
        let mut args = vec!["sysctl-read"];
        args.extend_from_slice(keys);
        self.sys
            .engine(&args)
            .text
            .lines()
            .filter_map(|l| l.strip_prefix("V "))
            .filter_map(|l| l.split_once(' '))
            .map(|(k, v)| (k.to_string(), v.to_string()))
            .collect()
    }

    /** Returns how many `key=value` writes failed. */
    fn write_sysctls(&self, pairs: &[String]) -> usize {
        if pairs.is_empty() {
            return 0;
        }
        let mut args = vec!["sysctl-write"];
        args.extend(pairs.iter().map(String::as_str));
        let out = self.sys.engine(&args);
        let missed = out.text.lines().filter(|l| l.starts_with("MISS ")).count();
        if !out.ok && missed == 0 { pairs.len() } else { missed }
    }

    fn write_sysctl(&self, path: &str, value: &str) -> bool {
        self.write_sysctls(&[format!("{path}={value}")]) == 0
    }

    pub fn preset(&self, name: &str) {
        let current = self.sysctls(&presets::KEYS);
        let mut original = crate::store::parse_kv(&self.store.read("sysctl_backup.txt"));
        if original.is_empty() {
            if name == "default" {
                self.info("Preset default: no original backup yet, system values left unchanged");
                return;
            }
            let body: String = current
                .iter()
                .filter(|(_, v)| !v.is_empty() && v.split_whitespace().all(|n| n.parse::<i64>().is_ok()))
                .map(|(k, v)| format!("{k}={v}\n"))
                .collect();
            if body.is_empty() || !self.store.write("sysctl_backup.txt", &body) {
                self.log(false, "Preset: original values could not be saved, left unchanged");
                return;
            }
            original = crate::store::parse_kv(&body);
        }
        let table = presets::table(name);
        let writes: Vec<String> = presets::KEYS
            .iter()
            .enumerate()
            .filter_map(|(i, key)| {
                let saved = original.get(*key)?;
                let value = if name == "default" { saved.as_str() } else { table[i] };
                (current.get(*key).map(String::as_str) != Some(value)).then(|| format!("{key}={value}"))
            })
            .collect();
        let missed = self.write_sysctls(&writes);
        let mode = if presets::wifi_low_latency(name) { "enabled" } else { "disabled" };
        let wifi = self.sys.sh(&format!("cmd wifi force-low-latency-mode {mode} 2>/dev/null")).ok;
        self.sys.engine(&["qdisc"]);
        self.log(
            missed == 0 && wifi,
            &format!("Network preset: {name} ({}/{} applied)", writes.len() - missed, writes.len()),
        );
    }

    fn tcp_original(&self) -> Option<String> {
        crate::store::parse_kv(&self.store.read("tcp_backup.txt"))
            .remove("tcp_congestion_control")
            .filter(|v| !v.is_empty())
    }

    /** Sets the first available candidate. An empty list restores the kernel default. */
    pub fn tcp(&self, candidates: &[&str]) {
        if candidates.is_empty() {
            if let Some(original) = self.tcp_original() {
                let ok = self.write_sysctl(TCP_PATH, &original);
                self.log(ok, &format!("TCP congestion control: {original} (default restored)"));
            }
            return;
        }
        let paths = ["/proc/sys/net/ipv4/tcp_available_congestion_control", TCP_PATH];
        let now = self.sysctls(&paths);
        if self.tcp_original().is_none() {
            let saved = now.get(TCP_PATH).filter(|v| !v.is_empty()).is_some_and(|v| {
                self.store.write("tcp_backup.txt", &format!("tcp_congestion_control={v}\n"))
            });
            if !saved {
                self.log(false, "TCP congestion control: original not saved, left unchanged");
                return;
            }
        }
        let available = now.get(paths[0]).cloned().unwrap_or_default();
        for algo in candidates {
            if available.split_whitespace().any(|a| a == *algo) && self.write_sysctl(TCP_PATH, algo) {
                self.log(true, &format!("TCP congestion control: {algo}"));
                return;
            }
        }
        self.log(false, &format!("TCP congestion control: none of {candidates:?} could be set"));
    }

    pub fn toggle(&self, name: &str, on: bool) {
        match name {
            "net_state" => self.net_state(on),
            "saver" => self.data_saver(on),
            "nic" => self.nic(on),
            "irq" => self.irq(on),
            "ksoft" => self.ksoft(on),
            "wifips" => self.wifi_jitter(on),
            "conntrack" => self.conntrack(on),
            // "tc" needs the live profile: the daemon shapes it.
            _ => {}
        }
    }

    pub fn nic(&self, off: bool) {
        let out = self.sys.engine(&["nic", if off { "off" } else { "on" }]).text;
        let verb = if off { "disabled" } else { "restored" };
        match result_counts(&out) {
            _ if out.contains("UNSUPPORTED") => self.info("NIC offloading: ethtool not available"),
            Some((ok, total)) if ok > 0 => self.log(true, &format!("NIC offloading: GRO/GSO {verb} on {ok}/{total}")),
            _ => self.info("NIC offloading: driver rejected changes"),
        }
    }

    pub fn irq(&self, pin: bool) {
        let out = self.sys.engine(&["irq", if pin { "pin" } else { "restore" }]).text;
        if out.contains("IRQBALANCE") {
            self.info("IRQ affinity left to irqbalance");
        } else {
            let (failed, total) = result_counts(&out).unwrap_or((1, 0));
            self.log(total == 0 || failed < total, &format!("IRQ affinity: {}/{total} IRQs", total.saturating_sub(failed)));
        }
    }

    pub fn ksoft(&self, boost: bool) {
        let out = self.sys.engine(&["ksoft", if boost { "boost" } else { "restore" }]).text;
        let ok = result_counts(&out).is_some_and(|r| r.0 == 0);
        self.log(ok, if boost { "Boosted ksoftirqd priority" } else { "Restored ksoftirqd priority" });
    }

    pub fn radio(&self, boost: bool) {
        self.sys.engine(&["rtboost", if boost { "boost" } else { "restore" }]);
    }

    pub fn wifi_jitter(&self, low: bool) {
        let out = self.sys.engine(&["wifips", if low { "off" } else { "on" }]).text;
        if out.starts_with("OK") {
            self.log(true, &format!("Wi-Fi low jitter: {}", if low { "on" } else { "restored" }));
        } else {
            self.info("Wi-Fi low jitter: skipped (no iw, no client Wi-Fi, or driver rejected)");
        }
    }

    fn conntrack(&self, on: bool) {
        let paths: Vec<String> = CT_FILES.iter().map(|f| format!("{CT_DIR}/{f}")).collect();
        if on {
            if CT_FILES.iter().all(|f| self.store.get(f).is_none()) {
                let refs: Vec<&str> = paths.iter().map(String::as_str).collect();
                let current = self.sysctls(&refs);
                for (file, path) in CT_FILES.iter().zip(&paths) {
                    if let Some(v) = current.get(path) {
                        self.store.put(file, Some(v));
                    }
                }
            }
            let Some(max) = self.store.get(CT_FILES[0]).and_then(|v| v.parse::<i64>().ok()).filter(|v| *v > 0) else {
                self.log(false, "ConnTrack: original table size unavailable, left unchanged");
                return;
            };
            let target = max.saturating_mul(2).clamp(65536, i32::MAX as i64);
            let ok = self.write_sysctl(&paths[0], &target.to_string());
            self.log(ok, &format!("ConnTrack: table size {target}"));
        } else {
            let pairs: Vec<String> = CT_FILES
                .iter()
                .zip(&paths)
                .filter_map(|(f, p)| Some(format!("{p}={}", self.store.get(f)?)))
                .collect();
            if pairs.is_empty() {
                self.info("ConnTrack: no backup to restore");
            } else {
                let ok = self.write_sysctls(&pairs) == 0;
                self.log(ok, "ConnTrack: defaults restored");
            }
        }
    }

    fn net_state(&self, disable: bool) {
        let get = |key: &str| self.sys.sh(&format!("settings get global {key}")).text.trim().to_string();
        let bit = |v: &String| v == "0" || v == "1";
        if disable {
            for key in ["wifi_scan_always_enabled", "wifi_verbose_logging_enabled", "netstats_enabled"] {
                if self.store.get(key).is_none() {
                    self.store.put(key, Some(&get(key)));
                }
            }
            let ok = self
                .sys
                .sh("cmd wifi set-scan-always-available disabled && cmd wifi set-verbose-logging disabled -l 0 && settings put global netstats_enabled 0")
                .ok;
            self.log(ok, "Network State disabled");
        } else {
            let Some(scan) = self.store.get("wifi_scan_always_enabled") else { return };
            let mode = if scan == "0" { "disabled" } else { "enabled" };
            let mut script = format!("cmd wifi set-scan-always-available {mode}");
            if let Some(v) = self.store.get("wifi_verbose_logging_enabled").filter(bit) {
                let arg = if v == "1" { "enabled -l 1" } else { "disabled -l 0" };
                script += &format!("\ncmd wifi set-verbose-logging {arg}");
            }
            if let Some(v) = self.store.get("netstats_enabled").filter(bit) {
                script += &format!("\nsettings put global netstats_enabled {v}");
            }
            let ok = self.sys.sh(&script).ok;
            self.log(ok, "Network State restored");
        }
    }

    fn data_saver(&self, on: bool) {
        const KEY: &str = "ingress_rate_limit_bytes_per_second";
        if on && self.store.get("saver_original_policy").is_none() {
            let policy = self.sys.sh("cmd netpolicy get restrict-background 2>/dev/null").text.to_lowercase();
            let original = if policy.contains("enabled") {
                Some("1")
            } else if policy.contains("disabled") {
                Some("0")
            } else {
                None
            };
            if let Some(original) = original {
                let ingress = self.sys.sh(&format!("settings get global {KEY}")).text.trim().to_string();
                self.store.put("saver_original_ingress", Some(&ingress));
                self.store.put("saver_original_policy", Some(original));
            }
        }
        let script = if on {
            let sdk: u32 = self.sys.sh("getprop ro.build.version.sdk").text.trim().parse().unwrap_or(0);
            let mut s = "cmd netpolicy set restrict-background true".to_string();
            if sdk >= 33 {
                s += &format!(" && cmd settings put global {KEY} 1048576");
            }
            s
        } else {
            let Some(policy) = self.store.get("saver_original_policy") else { return };
            let restore = match self.store.get("saver_original_ingress") {
                Some(v) if !v.is_empty() && v.len() <= 18 && v.bytes().all(|b| b.is_ascii_digit()) => {
                    format!("cmd settings put global {KEY} {v}")
                }
                _ => format!("cmd settings delete global {KEY}"),
            };
            format!("cmd netpolicy set restrict-background {} && {restore}", policy == "1")
        };
        let ok = self.sys.sh(&script).ok;
        self.log(ok, if on { "Data Saver enabled" } else { "Data Saver restored" });
    }

    pub fn ipv6_disable(&self, disable: bool, boot: bool) {
        let out = self.sys.engine(&["ipv6", if disable { "off" } else { "on" }, if boot { "boot" } else { "live" }]);
        let text = if out.text.contains("IPV6ONLY") {
            "IPv6 toggle refused: this carrier is IPv6-only"
        } else if disable {
            "IPv6 disabled"
        } else {
            "IPv6 enabled"
        };
        self.log(out.ok && !out.text.contains("BACKUP_FAILED"), text);
    }

    pub fn ipv6_optimize(&self, on: bool) {
        let out = self.sys.engine(&["ipv6opt", if on { "on" } else { "off" }]);
        self.log(out.ok, if on { "IPv6 optimize applied" } else { "IPv6 optimize restored" });
    }

    // --- Private DNS -----------------------------------------------------

    fn dns_now(&self) -> Option<(String, String)> {
        let mode = self.sys.sh("settings get global private_dns_mode");
        let host = self.sys.sh("settings get global private_dns_specifier");
        (mode.ok && host.ok).then(|| (mode.text.trim().into(), host.text.trim().into()))
    }

    fn dns_save_original(&self, mode: &str, host: &str) {
        if self.store.get("dns_original_mode").is_none() {
            self.store.put("dns_original_specifier", Some(host));
            self.store.put("dns_original_mode", Some(mode));
        }
    }

    pub fn dns_restore(&self) -> bool {
        let Some(mode) = self.store.get("dns_original_mode") else { return true };
        let host = self.store.get("dns_original_specifier").unwrap_or_else(|| "null".into());
        let absent = |v: &str| v.is_empty() || v == "null";
        if !["null", "", "off", "opportunistic", "hostname"].contains(&mode.as_str())
            || (!absent(&host) && !crate::store::valid_host(&host))
        {
            return false;
        }
        let set = |key: &str, value: &str| {
            if absent(value) {
                format!("settings delete global {key}")
            } else {
                format!("settings put global {key} '{value}'")
            }
        };
        let script = format!("{}\n{}", set("private_dns_specifier", &host), set("private_dns_mode", &mode));
        let ok = self.sys.sh(&script).ok;
        if ok {
            // Forget the original, so later network changes leave the user's DNS alone.
            self.store.put("dns_original_mode", None);
            self.store.put("dns_original_specifier", None);
        }
        self.log(ok, "Private DNS: original settings restored");
        ok
    }

    pub fn dns_apply(&self, wanted: &str) {
        if wanted == "default" || wanted.is_empty() {
            self.dns_restore();
            return;
        }
        if !crate::store::valid_host(wanted) {
            self.log(false, "Private DNS: invalid host rejected");
            return;
        }
        let Some((mode, host)) = self.dns_now() else {
            self.log(false, "Private DNS: could not read original settings");
            return;
        };
        self.dns_save_original(&mode, &host);
        if mode == "hostname" && host == wanted {
            return;
        }
        let ok = self
            .sys
            .sh(&format!("settings put global private_dns_specifier '{wanted}'\nsettings put global private_dns_mode hostname"))
            .ok;
        self.log(ok, &format!("Private DNS: {wanted}"));
    }

    /** While a hotspot is active a fixed resolver breaks tethered clients, so it is relaxed. */
    pub fn dns_relax(&self) {
        let Some((mode, host)) = self.dns_now() else { return };
        self.dns_save_original(&mode, &host);
        if mode != "opportunistic" {
            self.sys.sh("settings put global private_dns_mode opportunistic\nsettings delete global private_dns_specifier");
            self.info("Private DNS: relaxed while the hotspot is active");
        }
    }

    // --- per-app firewall ------------------------------------------------

    /** UIDs of a package across all users, from the package database. */
    pub fn uids(&self, package: &str) -> Vec<u32> {
        let list = self.sys.read("/data/system/packages.list").unwrap_or_default();
        let base = list.lines().find_map(|l| {
            let mut f = l.split_whitespace();
            (f.next()? == package).then(|| f.next()?.parse::<u32>().ok())?
        });
        let Some(base) = base else { return Vec::new() };
        if base >= 100_000 {
            return vec![base];
        }
        let mut users: BTreeSet<u32> = self.sys.list("/data/user").iter().filter_map(|u| u.parse().ok()).collect();
        users.insert(0);
        users.iter().map(|u| u * 100_000 + base).collect()
    }

    fn rule_present(&self, table: &str, rule: &str) -> bool {
        self.sys.sh(&format!("iptables -w {table} -C OUTPUT {rule} && ip6tables -w {table} -C OUTPUT {rule}")).ok
    }

    fn insert_rule(&self, table: &str, rule: &str) {
        for bin in ["iptables", "ip6tables"] {
            self.sys.sh(&format!(
                "{bin} -w {table} -C OUTPUT {rule} 2>/dev/null || {bin} -w {table} -I OUTPUT {rule}"
            ));
        }
    }

    fn delete_rule(&self, table: &str, rule: &str) {
        for bin in ["iptables", "ip6tables"] {
            // Bounded: a tool that always "succeeds" must not spin the daemon.
            self.sys.sh(&format!(
                "n=0; while [ $n -lt 16 ] && {bin} -w {table} -D OUTPUT {rule} 2>/dev/null; do n=$((n+1)); done"
            ));
        }
    }

    fn reject(uid: u32) -> String {
        format!("-m owner --uid-owner {uid} -j REJECT")
    }

    /** Installs missing rules only: netd restarts can flush them. */
    pub fn isolate(&self, package: &str) {
        let missing: Vec<u32> = self
            .uids(package)
            .into_iter()
            .filter(|u| !self.rule_present("", &Self::reject(*u)))
            .collect();
        if missing.is_empty() {
            return;
        }
        for uid in &missing {
            self.insert_rule("", &Self::reject(*uid));
        }
        let ok = missing.iter().all(|u| self.rule_present("", &Self::reject(*u)));
        self.log(ok, &format!("Isolated {package}"));
    }

    pub fn unisolate(&self, package: &str) {
        for uid in self.uids(package) {
            self.delete_rule("", &Self::reject(uid));
        }
        self.log(true, &format!("Restored {package}"));
    }

    fn boost_actions() -> [String; 2] {
        ["-j DSCP --set-dscp 46".into(), format!("-j MARK --set-mark {BOOST_MARK}")]
    }

    pub fn boost(&self, package: &str) {
        let [dscp, mark] = Self::boost_actions();
        for uid in self.uids(package) {
            let rule = |a: &str| format!("-m owner --uid-owner {uid} {a}");
            if self.rule_present("-t mangle", &rule(&dscp)) || self.rule_present("-t mangle", &rule(&mark)) {
                continue;
            }
            self.insert_rule("-t mangle", &rule(&dscp));
            if !self.rule_present("-t mangle", &rule(&dscp)) {
                self.insert_rule("-t mangle", &rule(&mark));
            }
        }
    }

    pub fn unboost(&self, package: &str) {
        for uid in self.uids(package) {
            for action in Self::boost_actions() {
                self.delete_rule("-t mangle", &format!("-m owner --uid-owner {uid} {action}"));
            }
        }
    }
}

#[cfg(test)]
pub(crate) mod fake {
    use super::*;
    use std::cell::RefCell;

    #[derive(Default)]
    pub struct Fake {
        pub calls: RefCell<Vec<String>>,
        /** First matching prefix wins; unmatched commands succeed with no output. */
        pub answers: RefCell<Vec<(String, bool, String)>>,
    }

    impl Fake {
        pub fn answer(&self, prefix: &str, ok: bool, text: &str) {
            self.answers.borrow_mut().insert(0, (prefix.into(), ok, text.into()));
        }
        fn run(&self, call: String) -> Out {
            let found = self.answers.borrow().iter().find(|a| call.starts_with(&a.0)).map(|a| (a.1, a.2.clone()));
            self.calls.borrow_mut().push(call);
            let (ok, text) = found.unwrap_or((true, String::new()));
            Out { ok, text }
        }
        pub fn count(&self, needle: &str) -> usize {
            self.calls.borrow().iter().filter(|c| c.contains(needle)).count()
        }
    }

    impl System for Fake {
        fn engine(&self, args: &[&str]) -> Out {
            self.run(args.join(" "))
        }
        fn sh(&self, script: &str) -> Out {
            self.run(format!("sh:{script}"))
        }
        fn read(&self, path: &str) -> Option<String> {
            (path == "/data/system/packages.list").then(|| "com.a 10123 0 /data\ncom.sys 1000 0 /data\n".into())
        }
        fn list(&self, _: &str) -> Vec<String> {
            vec!["0".into(), "10".into()]
        }
    }
}

#[cfg(test)]
mod tests {
    use super::fake::Fake;
    use super::*;
    use crate::store::test_store;

    fn current(value: &str) -> String {
        presets::KEYS.iter().map(|k| format!("V {k} {value}\n")).collect()
    }

    #[test]
    fn default_preset_without_backup_writes_nothing() {
        let (f, s) = (Fake::default(), test_store("t1"));
        Tuner { sys: &f, store: &s }.preset("default");
        assert_eq!(f.count("sysctl-write"), 0);
    }

    #[test]
    fn first_original_survives_later_presets_and_restores() {
        let (f, s) = (Fake::default(), test_store("t2"));
        let t = Tuner { sys: &f, store: &s };
        f.answer("sysctl-read", true, &current("7"));
        t.preset("game");
        f.answer("sysctl-read", true, &current("9"));
        t.preset("download");
        assert!(s.read("sysctl_backup.txt").contains("netdev_budget=7"));
        f.calls.borrow_mut().clear();
        t.preset("default");
        assert_eq!(f.count("netdev_budget=7"), 1);
    }

    #[test]
    fn preset_refuses_to_change_values_it_cannot_back_up() {
        let (f, s) = (Fake::default(), test_store("t3"));
        Tuner { sys: &f, store: &s }.preset("game");
        assert_eq!(f.count("sysctl-write"), 0);
    }

    #[test]
    fn uids_cover_every_user_but_not_system_clones() {
        let (f, s) = (Fake::default(), test_store("t4"));
        let t = Tuner { sys: &f, store: &s };
        assert_eq!(t.uids("com.a"), vec![10123, 1_010_123]);
        assert!(t.uids("com.missing").is_empty());
    }

    #[test]
    fn dns_restore_returns_the_first_original() {
        let (f, s) = (Fake::default(), test_store("t5"));
        let t = Tuner { sys: &f, store: &s };
        f.answer("sh:settings get global private_dns_mode", true, "off\n");
        f.answer("sh:settings get global private_dns_specifier", true, "null\n");
        t.dns_apply("one.one.one.one");
        t.dns_apply("dns.google");
        assert!(t.dns_restore());
        assert_eq!(f.count("settings put global private_dns_mode 'off'"), 1);
        // Once restored, a DNS the user picks in Android settings must be left alone.
        f.calls.borrow_mut().clear();
        assert!(t.dns_restore());
        assert!(f.calls.borrow().is_empty());
    }

    #[test]
    fn disabling_an_untouched_toggle_changes_nothing() {
        let (f, s) = (Fake::default(), test_store("t6"));
        let t = Tuner { sys: &f, store: &s };
        t.toggle("saver", false);
        t.toggle("net_state", false);
        assert!(f.calls.borrow().is_empty());
    }
}
