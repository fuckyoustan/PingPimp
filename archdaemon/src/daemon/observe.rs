use super::*;
use policy::Observation;

pub fn system(tool: &str, args: &[&str]) -> ResultLine {
    execute(&Path::new("/system/bin").join(tool), args)
}
fn field<T: std::str::FromStr>(line: &str, key: &str) -> Option<T> {
    line.split_whitespace()
        .find_map(|w| w.strip_prefix(key)?.parse().ok())
}

pub fn sample() -> Observation {
    let mut o = Observation::default();
    let power = system("dumpsys", &["power"]);
    o.screen = power.0 == 0
        && (power.1.contains("mWakefulness=Awake") || power.1.contains("Display Power: state=ON"));
    o.saver = power.1.contains("mLowPowerModeEnabled=true")
        || power.1.contains("mBatterySaverEnabled=true");
    let route = invoke("routedetails", &[]).1;
    let name: String = field(&route, "dev=").unwrap_or_default();
    if crate::util::valid_iface(&name) {
        o.iface = name;
    }
    let snap = invoke("snapshot", &[]).1;
    o.network = format!(
        "{} {} {}",
        route,
        snap,
        crate::util::prop("gsm.sim.operator.numeric")
    );
    o.hotspot = snap
        .lines()
        .find(|l| l.starts_with("AP"))
        .map(|s| s.split_whitespace().count() > 1);
    o.vpn = snap
        .lines()
        .find(|l| l.starts_with("VPN"))
        .is_none_or(|s| s.split_whitespace().count() > 1)
        || ["tun", "wg", "ppp", "ipsec", "tailscale"]
            .iter()
            .any(|p| o.iface.starts_with(p));
    if !o.iface.is_empty() {
        let stat = invoke("ifstat", &[&o.iface]).1;
        o.rx = field(&stat, "rx=");
        o.mtu = field(&stat, "mtu=").unwrap_or_default();
    }
    o
}

#[derive(Default)]
pub struct Probes {
    metadata: std::collections::BTreeMap<String, (Option<u8>, bool)>,
    health: Option<(String, u64, Observation)>,
    segments: (u64, u64),
    mtu: Option<(String, u64, u32)>,
}
impl Probes {
    pub fn read(&mut self, now: u64, smart: bool) -> Observation {
        let mut o = sample();
        if !o.screen || o.iface.is_empty() {
            return o;
        }
        if smart {
            o.foreground = invoke("fg", &["org.pingpimp"]).1;
            let pkg = &o.foreground;
            if archconfig::package(pkg) {
                let &(category, browser) =
                    &*self.metadata.entry(pkg.clone()).or_insert_with(|| {
                        let dump = system("dumpsys", &["package", pkg]).1;
                        let category = if dump.contains("IS_GAME") {
                            Some(0)
                        } else {
                            field(&dump, "category=").or_else(|| field(&dump, "appCategory="))
                        };
                        let browser = system(
                            "cmd",
                            &[
                                "package",
                                "query-activities",
                                "--components",
                                "-a",
                                "android.intent.action.VIEW",
                                "-c",
                                "android.intent.category.BROWSABLE",
                                "-d",
                                "https://example.com/",
                                "-p",
                                pkg,
                            ],
                        )
                        .1
                        .lines()
                        .any(|l| l.trim().split_once('/').is_some_and(|(p, _)| p == pkg));
                        (category, browser)
                    });
                o.category = category;
                o.browser = browser;
            }
        }
        if let Some((_, _, last)) = self
            .health
            .as_ref()
            .filter(|(net, t, _)| net == &o.network && now - *t < 60000)
        {
            o.score = last.score;
            o.rtt = last.rtt;
            o.loss = last.loss;
            o.rssi = last.rssi;
            o.freq = last.freq;
        } else {
            let health = invoke("health", &["4", "2000", "1.1.1.1"]).1;
            let retrans = invoke("retrans", &[]).1;
            let mut penalty = 0;
            if let (Some(sent), Some(re)) = (
                field::<u64>(&retrans, "out="),
                field::<u64>(&retrans, "re="),
            ) {
                let (old, retried) = self.segments;
                if sent > old && re >= retried {
                    penalty = (((re - retried).saturating_mul(100) / (sent - old)).min(7) as u32
                        * 3)
                    .min(20);
                }
                self.segments = (sent, re);
            }
            if let (Some(rtt), Some(loss), Some(jitter)) = (
                field::<u32>(&health, "rtt="),
                field::<u32>(&health, "loss="),
                field::<u32>(&health, "jitter="),
            ) {
                o.rtt = rtt;
                o.loss = loss;
                o.score =
                    Some(100 - (rtt / 6).min(30) - (loss * 3).min(35) - jitter.min(15) - penalty);
            } else if health == "DEAD" {
                o.rtt = 999;
                o.loss = 100;
                o.score = Some(35);
            }
            if o.iface.starts_with("wlan") {
                let link = invoke("wifilink", &[&o.iface]).1;
                o.rssi = field(&link, "rssi=").unwrap_or_default();
                o.freq = field(&link, "freq=").unwrap_or_default();
            }
            self.health = Some((o.network.clone(), now, o.clone()));
        }
        if !o.vpn
            && o.hotspot == Some(false)
            && o.mtu >= 1280
            && !o.iface.starts_with("wlan")
            && !o.iface.starts_with("v4-")
        {
            if let Some((_, _, v)) = self
                .mtu
                .as_ref()
                .filter(|(net, t, _)| net == &o.network && now - *t < 604800000)
            {
                o.target = (*v).min(o.mtu);
            } else if let Some(raw) = invoke("mtu-search", &[])
                .1
                .strip_prefix("MTU ")
                .and_then(|n| n.parse::<u32>().ok())
                .filter(|n| *n > 0)
            {
                o.target = raw.clamp(1280, o.mtu);
                self.mtu = Some((o.network.clone(), now, o.target));
            }
        }
        o
    }
}
