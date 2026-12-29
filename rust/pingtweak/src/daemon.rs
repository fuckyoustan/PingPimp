//! The long-running part: applies the saved config, follows changes made through the CLI,
//! and runs the adaptive loop (formerly TweakEngine.run and AdaptiveEngine in the app).

use std::collections::VecDeque;

use crate::classify::classify;
use crate::store::{Config, Store};
use crate::tuner::{System, Tuner};

const ENTER_BPS: u64 = 1_250_000;
const EXIT_BPS: u64 = 625_000;
const RATE_WINDOW_S: u64 = 90;
const CONFIRM_S: u64 = 5;
const DETECT_S: u64 = 30;
const ADAPT_S: u64 = 120;
const HW_S: u64 = 300;
const ISOLATION_S: u64 = 150;
const IDLE_S: u64 = 300;
const MTU_CACHE_S: u64 = 7 * 24 * 3600;

pub fn score(rtt: u64, loss: u64, jitter: u64, retrans_percent: u64) -> u64 {
    100u64.saturating_sub((rtt / 6).min(30) + (loss * 3).min(35) + jitter.min(15) + (retrans_percent * 3).min(20))
}

fn field(text: &str, key: &str) -> Option<i64> {
    let rest = &text[text.find(key)? + key.len()..];
    let end = rest.find(|c: char| !(c.is_ascii_digit() || c == '-')).unwrap_or(rest.len());
    rest[..end].parse().ok()
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Profile {
    Weak,
    LowLatency,
}

impl Profile {
    fn name(self) -> &'static str {
        match self {
            Profile::Weak => "WEAK_NETWORK",
            Profile::LowLatency => "LOW_LATENCY",
        }
    }
    /** (fq limit, fq flows, tx queue length) */
    fn limits(self) -> (u32, u32, u32) {
        match self {
            Profile::Weak => (256, 32, 1000),
            Profile::LowLatency => (1024, 1024, 500),
        }
    }
}

#[derive(Default, Clone)]
struct Snapshot {
    raw: String,
    vpn: Vec<String>,
    ap: Vec<String>,
}

pub struct Daemon<'a, S: System> {
    pub tuner: Tuner<'a, S>,
    applied: Config,
    profile: Option<Profile>,
    pending: Option<Profile>,
    activity: Option<&'static str>,
    notified: Option<&'static str>,
    candidate: Option<(&'static str, u64)>,
    samples: VecDeque<(u64, u64)>,
    rx_base: Option<(String, u64, u64)>,
    snapshot: Snapshot,
    tc_key: String,
    prev_segs: (i64, i64),
    last_adapt: Option<u64>,
    last_detect: Option<u64>,
    last_hw: Option<u64>,
    last_isolation: Option<u64>,
}

fn due(last: Option<u64>, now: u64, period: u64) -> bool {
    last.is_none_or(|l| now.saturating_sub(l) >= period)
}

impl<'a, S: System> Daemon<'a, S> {
    pub fn new(sys: &'a S, store: &'a Store) -> Self {
        Daemon {
            tuner: Tuner { sys, store },
            applied: Config::default(),
            profile: None,
            pending: None,
            activity: None,
            notified: None,
            candidate: None,
            samples: VecDeque::new(),
            rx_base: None,
            snapshot: Snapshot::default(),
            tc_key: String::new(),
            prev_segs: (0, 0),
            last_adapt: None,
            last_detect: None,
            last_hw: None,
            last_isolation: None,
        }
    }

    fn sys(&self) -> &'a S {
        self.tuner.sys
    }

    fn store(&self) -> &'a Store {
        self.tuner.store
    }

    /**
     * Brings the device from the last applied config to `new`. Only differences are touched,
     * so a fresh daemon (applied = all defaults) never disturbs values the user did not choose.
     */
    pub fn reconcile(&mut self, new: Config, boot: bool) {
        let old = std::mem::replace(&mut self.applied, new.clone());
        let preset_changed = old.preset != new.preset || (old.auto && !new.auto);
        if old.auto && !new.auto {
            self.activity = None;
            self.candidate = None;
        }
        if preset_changed && self.activity.is_none() {
            self.tuner.preset(&new.preset);
        }
        if old.ipv6 != new.ipv6 {
            match old.ipv6.as_str() {
                "disable" => self.tuner.ipv6_disable(false, false),
                "optimize" => self.tuner.ipv6_optimize(false),
                _ => {}
            }
            match new.ipv6.as_str() {
                "disable" => self.tuner.ipv6_disable(true, boot),
                "optimize" => self.tuner.ipv6_optimize(true),
                _ => {}
            }
        }
        if old.tcp != new.tcp || (old.auto && !new.auto) {
            if new.tcp.is_empty() {
                self.tuner.tcp(&[]);
            } else {
                self.tuner.tcp(&[&new.tcp]);
            }
        }
        for t in crate::store::TOGGLES {
            if old.on(t) != new.on(t) {
                self.tuner.toggle(t, new.on(t));
            }
        }
        if old.on("tc") != new.on("tc") {
            if new.on("tc") {
                self.shape();
            } else {
                self.sys().engine(&["tclear"]);
                self.tc_key.clear();
            }
        }
        if old.auto && !new.auto {
            self.restore_hardware();
        }
        for p in old.isolated.difference(&new.isolated) {
            self.tuner.unisolate(p);
        }
        for p in new.isolated.difference(&old.isolated) {
            self.tuner.isolate(p);
        }
        for p in old.boosted.difference(&new.boosted) {
            self.tuner.unboost(p);
        }
        for p in &new.boosted {
            self.tuner.boost(p);
        }
        if old.dns_manual != new.dns_manual
            || old.dns_wifi != new.dns_wifi
            || old.dns_mobile != new.dns_mobile
            || old.auto != new.auto
        {
            self.sync_dns();
        }
        if old.auto && old.notify && !(new.auto && new.notify) {
            self.notify(if new.auto { "Notifikasi mode auto dimatikan" } else { "Mode auto nonaktif" });
            self.notified = None;
        }
        self.announce();
    }

    /** `text` is one of our own fixed strings: it is interpolated into a root shell. */
    fn notify(&self, text: &str) {
        // Posted as the shell user; `cmd notification` refuses uid 0 on some ROMs.
        let sent = self.sys().sh(&format!(
            "su 2000 -c \"cmd notification post -t PingPimp pingpimp_auto '{text}'\""
        ));
        if !sent.ok {
            self.store().log("FAIL", "Notification: could not be posted");
        }
    }

    /** Shows the profile auto mode is on, once per change. */
    fn announce(&mut self) {
        if !(self.applied.auto && self.applied.notify) || self.activity == self.notified {
            return;
        }
        if let Some(activity) = self.activity {
            self.notify(&format!("Mode auto: {activity}"));
            self.notified = self.activity;
        }
    }

    fn iface(&self) -> String {
        self.sys().engine(&["route"]).text.lines().next().unwrap_or("").trim().to_string()
    }

    fn ifstat(&self, iface: &str, key: &str) -> Option<i64> {
        field(&self.sys().engine(&["ifstat", iface]).text, key)
    }

    pub fn sync_dns(&mut self) {
        let c = self.applied.clone();
        let wanted = if !c.auto {
            c.dns_manual
        } else {
            let iface = self.iface();
            if iface.starts_with("wlan") {
                c.dns_wifi
            } else if ["rmnet", "ccmni", "v4-rmnet"].iter().any(|p| iface.starts_with(p)) {
                c.dns_mobile
            } else {
                return;
            }
        };
        let ap = self.sys().engine(&["softap"]).text;
        let hotspot = ap.strip_prefix("AP").is_some_and(|r| !r.trim().is_empty());
        if hotspot && wanted != "default" && !wanted.is_empty() {
            self.tuner.dns_relax();
        } else {
            self.tuner.dns_apply(&wanted);
        }
    }

    fn shape(&mut self) {
        let iface = self.iface();
        let profile = self.profile.unwrap_or(Profile::LowLatency);
        let kind = if self.activity == Some("game") { "game" } else { "default" };
        let key = format!("{kind}|{}|{iface}", profile.name());
        if key == self.tc_key {
            return;
        }
        let (limit, flows, _) = profile.limits();
        let out = self.sys().engine(&["tc", kind, &limit.to_string(), &flows.to_string()]).text;
        self.store().log("INFO", &format!("Traffic control: {}", out.lines().next().unwrap_or("no result")));
        self.tc_key = key;
    }

    fn retrans_percent(&mut self) -> u64 {
        let text = self.sys().engine(&["retrans"]).text;
        let (Some(out), Some(re)) = (field(&text, "out="), field(&text, "re=")) else { return 0 };
        let (d_out, d_re) = (out - self.prev_segs.0, re - self.prev_segs.1);
        self.prev_segs = (out, re);
        if d_out <= 0 || d_re < 0 { 0 } else { (d_re * 100 / d_out) as u64 }
    }

    fn mtu_target(&self, iface: &str, current: i64, now_unix: u64) -> i64 {
        if iface.starts_with("wlan") || iface.starts_with("v4-") {
            return current;
        }
        let gw = self.sys().engine(&["routedetails"]).text;
        let gw = gw.split("gw=").nth(1).unwrap_or("direct").trim().replace(['.', ':'], "_");
        let operator = self.sys().engine(&["getprop", "gsm.sim.operator.numeric"]).text;
        let key = format!("mtu_cache_{iface}_{gw}_{}", operator.trim().replace('=', "_"));
        if let Some(cached) = self.store().get(&key) {
            let mut it = cached.split(' ').map(|v| v.parse::<u64>().unwrap_or(0));
            let (mtu, at) = (it.next().unwrap_or(0), it.next().unwrap_or(0));
            if mtu > 0 && now_unix.saturating_sub(at) < MTU_CACHE_S {
                return mtu as i64;
            }
        }
        let out = self.sys().engine(&["mtu-search"]).text;
        match field(&out, "MTU ") {
            Some(raw) if raw > 0 => {
                let mtu = if current >= 1280 { raw.clamp(1280, current) } else { raw.min(current) };
                self.store().put(&key, Some(&format!("{mtu} {now_unix}")));
                mtu
            }
            _ => current,
        }
    }

    pub fn adapt(&mut self, now: u64, now_unix: u64) {
        let iface = self.iface();
        if iface.is_empty() {
            if self.profile.is_some() && self.applied.on("tc") {
                self.sys().engine(&["tclear"]);
            }
            self.profile = None;
            self.pending = None;
            self.tc_key.clear();
            self.store().write("status.conf", "online=0\n");
            return;
        }
        let health = self.sys().engine(&["health", "4", "2000", "1.1.1.1"]).text;
        let (rtt, loss, jitter) = match (field(&health, "rtt="), field(&health, "loss="), field(&health, "jitter=")) {
            (Some(r), Some(l), Some(j)) => (r as u64, l as u64, j as u64),
            _ => (999, 100, 0),
        };
        let retrans = self.retrans_percent();
        let score = score(rtt, loss, jitter, retrans);
        let wifi = iface.starts_with("wlan");
        let link = if wifi { self.sys().engine(&["wifilink", &iface]).text } else { String::new() };
        let rssi = field(&link, "rssi=").unwrap_or(0);
        let freq = field(&link, "freq=").unwrap_or(0);
        let wanted = if score < 65 || (rssi != 0 && rssi < -80) { Profile::Weak } else { Profile::LowLatency };
        // Two agreeing measurements before switching, so one bad ping does not flap.
        if Some(wanted) == self.profile {
            self.pending = None;
        } else if self.profile.is_none() || self.pending == Some(wanted) {
            self.profile = Some(wanted);
            self.pending = None;
            self.store().log("OK", &format!("Adaptive profile: {} (score {score})", wanted.name()));
        } else {
            self.pending = Some(wanted);
        }
        let profile = self.profile.unwrap_or(wanted);
        let mut mtu = self.ifstat(&iface, "mtu=").unwrap_or(1500);
        if !self.snapshot.vpn.contains(&iface) && !self.snapshot.ap.contains(&iface) {
            let target = self.mtu_target(&iface, mtu, now_unix);
            if target != mtu {
                self.sys().engine(&["setlink", &iface, "mtu", &target.to_string()]);
                mtu = target;
            }
            let txq = profile.limits().2;
            if self.ifstat(&iface, "txq=") != Some(txq as i64) {
                self.sys().engine(&["setlink", &iface, "txqlen", &txq.to_string()]);
            }
        }
        if due(self.last_hw, now, HW_S) {
            self.sys().engine(&["hwtweak"]);
            for p in &self.applied.boosted {
                self.tuner.boost(p);
            }
            self.last_hw = Some(now);
        }
        if self.applied.on("tc") {
            self.shape();
        }
        let band = match freq {
            f if !wifi || f <= 0 => "NONE",
            f if f >= 5925 => "GHZ_6",
            f if f >= 4900 => "GHZ_5",
            f if f >= 2400 => "GHZ_2_4",
            _ => "UNKNOWN",
        };
        let status = format!(
            "online=1\niface={iface}\nscore={score}\nrtt={rtt}\nloss={loss}\nrssi={rssi}\nband={band}\nprofile={}\nmtu={mtu}\nactivity={}\n",
            profile.name(),
            self.activity.unwrap_or("")
        );
        self.store().write("status.conf", &status);
    }

    fn sample(&mut self, now: u64) {
        let iface = self.iface();
        let Some(rx) = self.ifstat(&iface, "rx=").map(|v| v as u64) else { return };
        match &self.rx_base {
            Some((i, base, at)) if *i == iface && rx >= *base && now > *at && now - at <= RATE_WINDOW_S => {
                self.samples.push_back((now - at, rx - base));
            }
            _ => self.samples.clear(),
        }
        self.rx_base = Some((iface, rx, now));
        while self.samples.len() > 1 && self.samples.iter().map(|s| s.0).sum::<u64>() > RATE_WINDOW_S {
            self.samples.pop_front();
        }
    }

    fn rate(&self) -> u64 {
        let span: u64 = self.samples.iter().map(|s| s.0).sum();
        self.samples.iter().map(|s| s.1).sum::<u64>().checked_div(span).unwrap_or(0)
    }

    pub fn detect(&mut self, now: u64) {
        let fg = self.sys().engine(&["fg", "org.pingpimp"]).text.lines().next().unwrap_or("").trim().to_string();
        let class = classify(&fg, &self.store().read("categories.conf"));
        let line = if self.activity == Some("download") { EXIT_BPS } else { ENTER_BPS };
        let bulk = !fg.is_empty() && fg != "org.pingpimp" && class != "streaming" && self.rate() >= line;
        let found = if bulk { "download" } else { class };
        match self.candidate {
            Some((c, since)) if c == found => {
                if now.saturating_sub(since) >= CONFIRM_S && self.activity != Some(found) {
                    self.activity = Some(found);
                    self.store().log("OK", &format!("Smart Auto: {found} ({fg})"));
                    self.apply_activity(found);
                    self.announce();
                }
            }
            _ => self.candidate = Some((found, now)),
        }
    }

    fn apply_activity(&mut self, activity: &str) {
        self.tuner.preset(activity);
        self.tuner.tcp(match activity {
            "game" => &["westwood", "bbr", "cubic"],
            "download" | "streaming" => &["bbr", "cubic", "reno"],
            _ => &["cubic", "bbr", "reno"],
        });
        if activity == "game" {
            self.tuner.nic(true);
            self.tuner.irq(true);
            self.tuner.ksoft(true);
            self.tuner.radio(true);
        } else {
            self.restore_hardware();
        }
        if self.applied.on("tc") {
            self.shape();
        }
    }

    fn restore_hardware(&mut self) {
        if !self.applied.on("nic") {
            self.tuner.nic(false);
        }
        if !self.applied.on("irq") {
            self.tuner.irq(false);
        }
        if !self.applied.on("ksoft") {
            self.tuner.ksoft(false);
        }
        self.tuner.radio(false);
    }

    fn take_snapshot(&self) -> Snapshot {
        let raw = self.sys().engine(&["snapshot"]).text;
        let words = |p: &str| {
            raw.lines()
                .find_map(|l| l.strip_prefix(p))
                .unwrap_or("")
                .split_whitespace()
                .map(String::from)
                .collect::<Vec<_>>()
        };
        Snapshot { vpn: words("VPN"), ap: words("AP"), raw }
    }

    /** One loop pass; returns how long to sleep. `now` is monotonic seconds. */
    pub fn tick(&mut self, now: u64, now_unix: u64, screen_on: bool) -> u64 {
        if !screen_on && !due(self.last_adapt, now, IDLE_S) {
            return 60;
        }
        let snapshot = self.take_snapshot();
        let changed = snapshot.raw != self.snapshot.raw && !self.snapshot.raw.is_empty();
        self.snapshot = snapshot;
        if changed {
            self.store().log("INFO", "Network changed");
            self.sync_dns();
        }
        if changed || due(self.last_adapt, now, ADAPT_S) {
            self.adapt(now, now_unix);
            self.last_adapt = Some(now);
        }
        if screen_on && self.applied.auto {
            self.sample(now);
            if due(self.last_detect, now, DETECT_S) || self.candidate.map(|c| c.0) != self.activity {
                self.detect(now);
                self.last_detect = Some(now);
            }
        }
        if due(self.last_isolation, now, ISOLATION_S) {
            for p in &self.applied.isolated {
                self.tuner.isolate(p);
            }
            self.last_isolation = Some(now);
        }
        if screen_on { 15 } else { 60 }
    }

    /** Undoes everything that was applied, for pause and uninstall. */
    pub fn restore_all(&mut self) {
        let quiet = Config::default();
        self.reconcile(quiet, false);
        self.tuner.preset("default");
        self.tuner.dns_restore();
    }

    /** Lets `restore` in a fresh process undo what a previous daemon applied. */
    pub fn assume_applied(&mut self, config: Config) {
        self.applied = config;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::test_store;
    use crate::tuner::fake::Fake;

    fn config(pairs: &[(&str, &str)]) -> Config {
        let mut c = Config::default();
        for (k, v) in pairs {
            c.set(k, v).unwrap();
        }
        c
    }

    #[test]
    fn a_default_config_touches_nothing() {
        let (f, s) = (Fake::default(), test_store("d1"));
        Daemon::new(&f, &s).reconcile(Config::default(), true);
        assert!(f.calls.borrow().is_empty());
    }

    #[test]
    fn only_the_difference_is_applied() {
        let (f, s) = (Fake::default(), test_store("d2"));
        let mut d = Daemon::new(&f, &s);
        d.reconcile(config(&[("t_irq", "1")]), false);
        d.reconcile(config(&[("t_irq", "1"), ("t_nic", "1")]), false);
        assert_eq!(f.count("irq pin"), 1);
        d.reconcile(config(&[("t_nic", "1")]), false);
        assert_eq!(f.count("irq restore"), 1);
        assert_eq!(f.count("nic on"), 0);
    }

    #[test]
    fn ipv6_modes_undo_the_old_one_first() {
        let (f, s) = (Fake::default(), test_store("d3"));
        let mut d = Daemon::new(&f, &s);
        d.reconcile(config(&[("ipv6", "disable")]), true);
        d.reconcile(config(&[("ipv6", "optimize")]), false);
        let calls = f.calls.borrow().clone();
        assert_eq!(calls, ["ipv6 off boot", "ipv6 on live", "ipv6opt on"]);
    }

    #[test]
    fn profile_needs_two_bad_measurements() {
        let (f, s) = (Fake::default(), test_store("d4"));
        f.answer("route", true, "wlan0\n");
        f.answer("health", true, "rtt=20 loss=0 jitter=1");
        let mut d = Daemon::new(&f, &s);
        d.adapt(0, 0);
        f.answer("health", true, "DEAD");
        d.adapt(120, 120);
        assert_eq!(d.profile, Some(Profile::LowLatency));
        d.adapt(240, 240);
        assert_eq!(d.profile, Some(Profile::Weak));
    }

    #[test]
    fn auto_mode_notifies_each_new_profile_once() {
        let (f, s) = (Fake::default(), test_store("n1"));
        f.answer("fg", true, "com.tencent.ig\n");
        let mut d = Daemon::new(&f, &s);
        d.reconcile(config(&[("auto", "1"), ("notify", "1")]), false);
        for now in [0, CONFIRM_S, CONFIRM_S * 2] {
            d.detect(now);
        }
        assert_eq!(f.count("cmd notification post"), 1);
        assert_eq!(f.count("'Mode auto: game'"), 1);
    }

    #[test]
    fn profile_notification_is_off_unless_asked() {
        let (f, s) = (Fake::default(), test_store("n2"));
        f.answer("fg", true, "com.tencent.ig\n");
        let mut d = Daemon::new(&f, &s);
        d.reconcile(config(&[("auto", "1")]), false);
        d.detect(0);
        d.detect(CONFIRM_S);
        d.reconcile(config(&[]), false);
        assert_eq!(f.count("cmd notification"), 0);
    }

    #[test]
    fn enabling_the_notification_shows_the_current_profile() {
        let (f, s) = (Fake::default(), test_store("n3"));
        f.answer("fg", true, "com.tencent.ig\n");
        let mut d = Daemon::new(&f, &s);
        d.reconcile(config(&[("auto", "1")]), false);
        d.detect(0);
        d.detect(CONFIRM_S);
        d.reconcile(config(&[("auto", "1"), ("notify", "1")]), false);
        assert_eq!(f.count("'Mode auto: game'"), 1);
    }

    #[test]
    fn stale_profile_is_replaced_when_auto_or_notification_goes_off() {
        let (f, s) = (Fake::default(), test_store("n4"));
        let mut d = Daemon::new(&f, &s);
        d.reconcile(config(&[("auto", "1"), ("notify", "1")]), false);
        d.reconcile(config(&[("notify", "1")]), false);
        assert_eq!(f.count("'Mode auto nonaktif'"), 1);
        d.reconcile(config(&[("auto", "1"), ("notify", "1")]), false);
        d.reconcile(config(&[("auto", "1")]), false);
        assert_eq!(f.count("'Notifikasi mode auto dimatikan'"), 1);
    }

    #[test]
    fn smart_auto_confirms_before_switching() {
        let (f, s) = (Fake::default(), test_store("d5"));
        f.answer("fg", true, "com.tencent.ig\n");
        let mut d = Daemon::new(&f, &s);
        d.detect(0);
        assert_eq!(d.activity, None);
        d.detect(CONFIRM_S);
        assert_eq!(d.activity, Some("game"));
        assert_eq!(f.count("irq pin"), 1);
    }

    #[test]
    fn download_stays_while_a_social_app_is_in_front() {
        let (f, s) = (Fake::default(), test_store("d6"));
        f.answer("route", true, "wlan0\n");
        f.answer("fg", true, "com.whatsapp\n");
        f.answer("ifstat", true, "rx=0");
        let mut d = Daemon::new(&f, &s);
        d.sample(0);
        f.answer("ifstat", true, "rx=60000000");
        d.sample(15);
        d.detect(15);
        d.detect(15 + CONFIRM_S);
        assert_eq!(d.activity, Some("download"));
    }

    #[test]
    fn score_is_clamped() {
        assert_eq!(score(12, 0, 2, 0), 96);
        assert_eq!(score(999, 100, 99, 50), 0);
    }
}
