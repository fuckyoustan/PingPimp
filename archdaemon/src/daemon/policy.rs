use super::*;
use std::collections::{BTreeMap, VecDeque};

#[derive(Default, Clone)]
pub struct Observation {
    pub iface: String,
    pub network: String,
    pub vpn: bool,
    pub hotspot: Option<bool>,
    pub screen: bool,
    pub saver: bool,
    pub foreground: String,
    pub category: Option<u8>,
    pub browser: bool,
    pub rx: Option<u64>,
    pub rtt: u32,
    pub loss: u32,
    pub rssi: i32,
    pub freq: u32,
    pub score: Option<u32>,
    pub mtu: u32,
    pub target: u32,
}

pub fn classify(pkg: &str, category: Option<u8>, browser: bool) -> &'static str {
    if !archconfig::package(pkg) || pkg == "org.pingpimp" {
        return "default";
    }
    if category==Some(0)||"com.tencent.ig com.pubg com.activision com.mobile.legends com.moonton com.garena com.supercell com.miHoYo com.HoYoverse com.epicgames com.riotgames".split_whitespace().any(|p|pkg.starts_with(p)){return "game";}
    match category {
        Some(1 | 2) => return "streaming",
        Some(4) => return "social",
        _ if browser => return "browsing",
        _ => (),
    }
    let name = pkg.to_ascii_lowercase();
    for (id,long,short) in [
        ("streaming","youtube netflix spotify twitch hotstar primevideo disney mxtech music video movie stream player anime iptv radio podcast vimeo dailymotion soundcloud deezer tidal crunchyroll bilibili iqiyi youku vidio wetv tving hulu peacock paramount jellyfin kodi shahid jiocinema zee5 sonyliv catchplay","vlc tv hbo emby dazn plex viu nrk bbc itv"),
        ("social","whatsapp telegram instagram facebook twitter tiktok discord snapchat messenger threads reddit pinterest linkedin kakao wechat viber weibo bluesky mastodon tumblr sharechat douyin kuaishou xiaohongshu bereal zhihu social tencent.mm thoughtcrime.securesms","line vk imo zalo kik"),
        ("browsing","chrome firefox browser opera brave duckduckgo vivaldi sbrowser","edge kiwi via puffin")]{
        if long.split_whitespace().any(|p|name.contains(p))||name.split(['.','_','-']).any(|word|short.split_whitespace().any(|p|p==word)){return id;}
    }
    "default"
}

#[derive(Clone, Debug, PartialEq)]
pub struct Action {
    pub id: &'static str,
    pub value: String,
    pub iface: String,
    pub target: u32,
}
impl Action {
    pub fn new(id: &'static str, value: &str) -> Self {
        Self {
            id,
            value: value.into(),
            iface: String::new(),
            target: 0,
        }
    }
}

#[derive(Default)]
pub struct Policy {
    pub activity: String,
    pub interval: u64,
    pub weak: Option<bool>,
    pending: Option<bool>,
    candidate: String,
    since: u64,
    samples: VecDeque<(u64, u64)>,
    network: String,
    applied: BTreeMap<&'static str, Action>,
    refresh: u64,
    revision: u64,
}
impl Policy {
    fn detect(&mut self, now: u64, o: &Observation) {
        let mut rate = 0;
        if let Some(rx) = o.rx {
            if self
                .samples
                .back()
                .is_some_and(|&(t, b)| now.saturating_sub(t) > 90000 || rx < b)
            {
                self.samples.clear();
            }
            self.samples.push_back((now, rx));
            while self.samples.len() > 1 && now.saturating_sub(self.samples[0].0) > 90000 {
                self.samples.pop_front();
            }
            let (time, bytes) = self.samples[0];
            rate = (rx - bytes).saturating_mul(1000) / now.saturating_sub(time).max(1);
        }
        let pkg = &o.foreground;
        let class = classify(pkg, o.category, o.browser);
        let found = profile(
            class,
            archconfig::package(pkg) && pkg != "org.pingpimp",
            rate,
            self.activity == "download",
        );
        if found != self.candidate {
            self.candidate = found.into();
            self.since = now;
        } else if now.saturating_sub(self.since) >= 5000 {
            self.activity = found.into();
        }
        if self.candidate != self.activity {
            self.interval = 5000;
        }
    }
    pub fn ack(&mut self, list: &[Action], failed: &[String]) {
        for a in list {
            if !failed.iter().any(|id| id == a.id) {
                self.applied.insert(a.id, a.clone());
            } else {
                self.applied.remove(a.id);
            }
        }
    }
    pub fn step(&mut self, now: u64, s: &Settings, o: &Observation) -> Vec<Action> {
        let changed = self.revision != s.revision;
        self.revision = s.revision;
        let smart = s.on("auto");
        self.interval = if !o.screen {
            300000
        } else if smart && !o.saver {
            30000
        } else {
            60000
        };
        if !o.screen && !changed && now < self.refresh && self.network == o.network {
            return vec![];
        }
        if self.network != o.network {
            self.samples.clear();
            self.network = o.network.clone();
            self.weak = None;
            self.pending = None;
            self.applied
                .retain(|k, _| !matches!(*k, "link" | "tc" | "wifips" | "nic" | "hardware"));
        }
        if !smart {
            self.activity.clear();
            self.candidate.clear();
            self.samples.clear();
        } else if o.screen && !o.iface.is_empty() {
            self.detect(now, o);
        }
        if let Some(score) = o.score {
            let weak = score < 65 || o.rssi < -80;
            if self.weak.is_none() || self.pending == Some(weak) {
                self.weak = Some(weak);
            }
            self.pending = Some(weak);
        }
        let preset = if self.activity.is_empty() {
            s.text("preset")
        } else {
            &self.activity
        };
        let game = smart && self.activity == "game";
        let tcp = if self.activity.is_empty() {
            s.text("tcpAlgo").into()
        } else {
            format!("auto:{}", self.activity)
        };
        let mut actions = vec![Action::new("preset", preset), Action::new("tcp", &tcp)];
        let safe = o.hotspot == Some(false) && !o.vpn && !o.iface.is_empty();
        let mut dns_action = Action::new("dns", "defer:");
        if o.hotspot.is_some() {
            let dns = if !smart {
                Some("dnsManual")
            } else if o.iface.starts_with("wlan") {
                Some("dnsWifi")
            } else if ["rmnet", "ccmni", "v4-rmnet"]
                .iter()
                .any(|p| o.iface.starts_with(p))
            {
                Some("dnsMobile")
            } else {
                None
            };
            if let Some(k) = dns {
                let host = s.text(k);
                dns_action = Action::new(
                    "dns",
                    if o.hotspot == Some(true) && host != "default" {
                        "relax:"
                    } else {
                        host
                    },
                );
            }
        }
        actions.push(dns_action);
        actions.push(Action::new(
            "ipv6",
            if o.hotspot == Some(false) {
                s.text("ipv6Mode")
            } else {
                "defer:"
            },
        ));
        let weak = self.weak == Some(true);
        for key in archconfig::TOGGLES.into_iter().chain(["rtboost"]) {
            let on = s.on(key) || (game && matches!(key, "nic" | "irq" | "ksoft" | "rtboost"));
            if on && matches!(key, "tc" | "wifips" | "nic") && !safe {
                actions.push(Action::new(key, "defer:"));
                continue;
            }
            let value = match (key, on) {
                (_, false) => "off",
                ("tc", true) if weak => {
                    if game {
                        "weak-game"
                    } else {
                        "weak"
                    }
                }
                ("tc", true) if game => "game",
                _ => "on",
            };
            actions.push(Action::new(key, value));
        }
        if safe && o.screen && self.weak.is_some() {
            let mut a = Action::new("link", if weak { "1000" } else { "500" });
            a.iface = o.iface.clone();
            a.target = o.target;
            actions.push(a);
            actions.push(Action::new("hardware", "on"));
        }
        let apps = format!(
            "{}|{}",
            s.list("isolated").join(","),
            s.list("boosted").join(",")
        );
        actions.push(Action::new("apps", &apps));
        if now >= self.refresh {
            self.refresh = now + 300000;
            self.applied.remove("apps");
            self.applied.remove("hardware");
        }
        actions.retain(|a| self.applied.get(a.id) != Some(a));
        actions
    }
}
