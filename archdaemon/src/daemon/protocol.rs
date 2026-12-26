use super::log::{ActivityLog, ActivityStatus};
use super::*;
use Value::*;

pub struct State<'a> {
    pub cfg: Settings,
    pub path: &'a Path,
    pub next: u64,
    pub policy: policy::Policy,
    pub metrics: policy::Observation,
    pub failed: Vec<String>,
    pub skipped: Vec<String>,
    pub logs: Vec<String>,
    pub activity: ActivityLog,
    pub applied: u64,
    pub remove: bool,
    pub sequence: u64,
}
impl<'a> State<'a> {
    pub fn open(path: &'a Path, cfg: Settings) -> Self {
        Self {
            path,
            cfg,
            next: 0,
            policy: Default::default(),
            metrics: Default::default(),
            failed: vec![],
            skipped: vec![],
            logs: vec![],
            activity: ActivityLog::new(path),
            applied: 0,
            remove: false,
            sequence: 0,
        }
    }
    pub fn due(&self, now: u64) -> bool {
        self.cfg.running && now >= self.next
    }
    pub fn log(&mut self, msg: String) {
        if self.logs.len() == 32 {
            self.logs.remove(0);
        }
        self.logs.push(msg.chars().take(180).collect());
    }
    pub(super) fn record_outcome(&mut self, verb: &str, success: bool) {
        let (status, label) = if success {
            (ActivityStatus::Success, "OK")
        } else {
            (ActivityStatus::Failed, "failed")
        };
        let _ = self.activity.append(verb, status);
        self.log(format!("{verb}: {label}"));
    }
    pub fn status(&self) -> String {
        let s = &self.cfg;
        let o = &self.metrics;
        Map(Object::from([
            ("seq".into(), Number(self.sequence)),
            ("settings".into(), Map(s.values.clone())),
            ("configured".into(), Bool(s.has_preferences)),
            ("active".into(), Bool(s.running)),
            ("revision".into(), Number(s.revision)),
            ("applied".into(), Number(self.applied)),
            ("failed".into(), List(self.failed.clone())),
            ("skipped".into(), List(self.skipped.clone())),
            ("conflict".into(), Bool(backup::conflict(self.path))),
            (
                "imported".into(),
                Bool(self.path.with_extension("legacy").exists()),
            ),
            ("activity".into(), Text(self.policy.activity.clone())),
            ("iface".into(), Text(o.iface.clone())),
            ("rtt".into(), Number(o.rtt.into())),
            ("loss".into(), Number(o.loss.into())),
            ("rssi".into(), Text(o.rssi.to_string())),
            ("freq".into(), Number(o.freq.into())),
            (
                "score".into(),
                Text(o.score.map(|v| v.to_string()).unwrap_or_default()),
            ),
            ("mtu".into(), Number(o.mtu.into())),
            ("weak".into(), Bool(self.policy.weak == Some(true))),
            ("logs".into(), List(self.logs.clone())),
        ]))
        .json()
    }
    fn save(&mut self, next: Settings) -> io::Result<()> {
        persist(self.path, &next.encode())?;
        self.cfg = next;
        self.next = 0;
        Ok(())
    }
    pub fn restore(&mut self) -> io::Result<()> {
        let mut next = self.cfg.clone();
        next.running = false;
        if next.on("res") {
            next.patch(&Object::from([("res".into(), Bool(false))]))?;
        }
        self.save(next)?;
        self.policy = Default::default();
        self.applied = 0;
        self.failed = vec!["restore".into()];
        undo_actions(self.path, |_| true)?;
        self.failed.clear();
        self.skipped.clear();
        Ok(())
    }
}
pub fn request(line: &str) -> Option<(u64, &str, Object)> {
    let (id, body) = line.strip_prefix("REQ ")?.split_once(' ')?;
    let (verb, payload) = body.split_once(' ').unwrap_or((body, "{}"));
    Some((id.parse().ok()?, verb, Parser(payload).object()?))
}
pub fn ping(id: u64) -> String {
    format!(
        "RES {id} 0 {{\"version\":\"{}\"}}",
        env!("CARGO_PKG_VERSION")
    )
}
pub fn diagnostic(line: &str, run: impl FnOnce(&str, &[&str]) -> ResultLine) -> String {
    let Some((id, "diagnostic", mut data)) = request(line) else {
        return "RES 0 64 {}".into();
    };
    let bad = || format!("RES {id} 64 {{}}");
    let Some(Text(name)) = data.remove("name") else {
        return bad();
    };
    if !data.is_empty() {
        return bad();
    }
    let (code, out) = match name.as_str() {
        "softap" | "ipv6check" => run(&name, &[]),
        "tcp" => run(
            "sysctl-read",
            &[
                "/proc/sys/net/ipv4/tcp_available_congestion_control",
                archconfig::TCP,
            ],
        ),
        _ => return bad(),
    };
    let body = quote(&out);
    if body.len() > 64000 {
        return bad();
    }
    format!("RES {id} {code} {{\"output\":{body}}}")
}

fn log_page(id: u64, mut data: Object, activity: &ActivityLog) -> String {
    let bad = || format!("RES {id} 64 {{}}");
    let Some(Number(offset)) = data.remove("offset") else {
        return bad();
    };
    let total = match data.remove("total") {
        None => None,
        Some(Number(n)) => Some(n as usize),
        _ => return bad(),
    };
    if !data.is_empty() {
        return bad();
    }
    let Ok(p) = activity.page(offset as usize, total) else {
        return bad();
    };
    format!(
        "RES {id} 0 {{\"offset\":{},\"total\":{},\"next\":{},\"text\":{}}}",
        p.offset,
        p.total,
        p.next,
        quote(&p.text)
    )
}

pub fn dispatch(line: &str, s: &mut State) -> String {
    let Some((id, verb, mut data)) = request(line) else {
        let id = line
            .strip_prefix("REQ ")
            .and_then(|l| l.split(' ').next()?.parse::<u64>().ok())
            .unwrap_or(0);
        return format!("RES {id} 64 {{}}");
    };
    let bad = || format!("RES {id} 64 {{}}");
    if verb == "log" {
        return log_page(id, data, &s.activity);
    }
    let mut next = s.cfg.clone();
    let result = match (verb, data.len()) {
        ("ping", 0) => return ping(id),
        ("status", 0) => return format!("RES {id} 0 {}", s.status()),
        ("config", 1) => {
            let Some(Map(changes)) = data.remove("set") else {
                return bad();
            };
            if next.patch(&changes).is_err() {
                return bad();
            }
            s.save(next)
        }
        ("apply", 0) => {
            if !next.has_preferences {
                if next
                    .patch(&Object::from([("res".into(), Bool(false))]))
                    .is_err()
                {
                    return bad();
                }
            }
            next.running = true;
            s.save(next).map(|_| {
                s.policy = Default::default();
                s.applied = 0;
            })
        }
        ("import", 1) => {
            let Some(Map(values)) = data.remove("originals") else {
                return bad();
            };
            backup::import(s.path, &values)
        }
        ("restore" | "uninstall", 0) => s.restore().map(|_| s.remove = verb == "uninstall"),
        (
            "ping" | "status" | "config" | "apply" | "import" | "diagnostic" | "restore"
            | "uninstall",
            _,
        ) => return bad(),
        _ => return format!("RES {id} 127 {{}}"),
    };
    s.sequence += 1;
    let exit = result.is_err() as i32;
    if !s.remove {
        s.record_outcome(verb, result.is_ok());
    }
    format!("RES {id} {exit} {}", s.status())
}
