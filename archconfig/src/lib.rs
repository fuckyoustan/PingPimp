use std::collections::BTreeMap;
use std::io;
mod migration;
pub mod presets;

pub const TOGGLES: [&str; 8] = [
    "net_state",
    "saver",
    "nic",
    "irq",
    "ksoft",
    "wifips",
    "conntrack",
    "tc",
];
pub const TCP: &str = "/proc/sys/net/ipv4/tcp_congestion_control";
pub const CT: [&str; 5] = [
    "/proc/sys/net/netfilter/nf_conntrack_max",
    "/proc/sys/net/netfilter/nf_conntrack_tcp_timeout_established",
    "/proc/sys/net/netfilter/nf_conntrack_tcp_timeout_time_wait",
    "/proc/sys/net/netfilter/nf_conntrack_udp_timeout",
    "/proc/sys/net/netfilter/nf_conntrack_udp_timeout_stream",
];

fn invalid() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "invalid preference")
}
pub fn hostname(s: &str) -> bool {
    s.len() <= 253
        && s.contains('.')
        && s.bytes().any(|b| b.is_ascii_alphabetic())
        && s.split('.').all(|part| {
            (1..=63).contains(&part.len())
                && !part.starts_with('-')
                && !part.ends_with('-')
                && part.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
        })
}
pub fn algorithm(s: &str) -> bool {
    (1..=32).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}
pub fn package(s: &str) -> bool {
    (1..=255).contains(&s.len())
        && s.split('.').all(|part| {
            !part.is_empty() && part.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
        })
}

#[derive(Clone, Debug, PartialEq)]
pub struct Settings {
    pub values: Object,
    pub has_preferences: bool,
    pub revision: u64,
    pub boot_id: String,
    pub running: bool,
}
impl Settings {
    pub fn on(&self, key: &str) -> bool {
        self.values.get(key) == Some(&Value::Bool(true))
    }
    pub fn text(&self, key: &str) -> &str {
        match self.values.get(key) {
            Some(Value::Text(v)) => v,
            _ => "",
        }
    }
    pub fn list(&self, key: &str) -> &[String] {
        match self.values.get(key) {
            Some(Value::List(v)) => v,
            _ => &[],
        }
    }
    pub fn patch(&mut self, changes: &Object) -> io::Result<()> {
        use Value::*;
        let mut values = self.values.clone();
        for (k, v) in changes {
            if !match (k.as_str(), v) {
                ("auto" | "res", Bool(_)) => true,
                (key, Bool(_)) => TOGGLES.contains(&key),
                ("preset", Text(s)) => presets::row(s).is_some(),
                ("ipv6Mode", Text(s)) => matches!(s.as_str(), "system" | "disable" | "optimize"),
                ("tcpAlgo", Text(s)) => s.is_empty() || algorithm(s),
                ("dnsManual" | "dnsWifi" | "dnsMobile", Text(s)) => s == "default" || hostname(s),
                ("boosted" | "isolated", List(v)) => v.iter().all(|p| package(p)),
                _ => false,
            } {
                return Err(invalid());
            }
            values.insert(k.clone(), v.clone());
        }
        if changes.is_empty() || Map(values.clone()).json().len() > 48 * 1024 {
            return Err(invalid());
        }
        if values != self.values || !self.has_preferences {
            self.revision = self.revision.checked_add(1).ok_or_else(invalid)?;
        }
        self.values = values;
        self.has_preferences = true;
        Ok(())
    }
    pub fn encode(&self) -> String {
        use Value::*;
        Map(Object::from([
            ("schema".into(), Number(3)),
            ("configured".into(), Bool(self.has_preferences)),
            ("revision".into(), Number(self.revision)),
            ("settings".into(), Map(self.values.clone())),
            ("boot".into(), Text(self.boot_id.clone())),
            ("running".into(), Bool(self.running)),
        ]))
        .json()
    }
}

pub struct Activation {
    pub active: bool,
}
impl Activation {
    pub fn boot(s: &Settings) -> Self {
        Self {
            active: s.has_preferences && s.on("res"),
        }
    }
    pub fn resume(s: &Settings, boot: &str) -> Self {
        if !boot.is_empty() && s.boot_id == boot {
            Self {
                active: s.has_preferences && s.running,
            }
        } else {
            Self::boot(s)
        }
    }
    pub fn apply_now(&mut self) {
        self.active = true;
    }
}
pub type Object = BTreeMap<String, Value>;

#[derive(Clone, Debug, PartialEq)]
pub enum Value {
    Bool(bool),
    Number(u64),
    Text(String),
    List(Vec<String>),
    Map(Object),
}

pub struct Parser<'a>(pub &'a str);

impl Parser<'_> {
    fn take(&mut self, token: &str) -> bool {
        self.0 = self.0.trim_start_matches([' ', '\t']);
        if let Some(rest) = self.0.strip_prefix(token) {
            self.0 = rest;
            true
        } else {
            false
        }
    }

    fn string(&mut self) -> Option<String> {
        self.take("\"").then_some(())?;
        let mut out = String::new();
        while let Some(c) = self.0.chars().next() {
            self.0 = &self.0[c.len_utf8()..];
            match c {
                '"' => return Some(out),
                '\\' => {
                    let escaped = self.0.chars().next()?;
                    out.push(match escaped {
                        '"' | '\\' | '/' => escaped,
                        't' => '\t',
                        _ => return None,
                    });
                    self.0 = &self.0[1..];
                }
                c if c.is_control() => return None,
                c => out.push(c),
            }
        }
        None
    }

    fn value(&mut self, depth: u8) -> Option<Value> {
        if depth > 6 {
            return None;
        }
        if self.take("true") {
            return Some(Value::Bool(true));
        }
        if self.take("false") {
            return Some(Value::Bool(false));
        }
        if self.take("{") {
            let mut map = Object::new();
            if !self.take("}") {
                loop {
                    let key = self.string()?;
                    if !self.take(":") || map.insert(key, self.value(depth + 1)?).is_some() {
                        return None;
                    }
                    if self.take("}") {
                        break;
                    }
                    if !self.take(",") {
                        return None;
                    }
                }
            }
            return Some(Value::Map(map));
        }
        if self.take("[") {
            let mut list = vec![];
            if !self.take("]") {
                loop {
                    list.push(self.string()?);
                    if self.take("]") {
                        break;
                    }
                    if !self.take(",") {
                        return None;
                    }
                }
            }
            return Some(Value::List(list));
        }
        if self.0.starts_with('"') {
            return self.string().map(Value::Text);
        }
        let len = self.0.bytes().take_while(u8::is_ascii_digit).count();
        let (num, rest) = self.0.split_at(len);
        if len > 1 && num.starts_with('0') {
            return None;
        }
        self.0 = rest;
        num.parse().ok().map(Value::Number)
    }

    pub fn object(&mut self) -> Option<Object> {
        let Value::Map(map) = self.value(0)? else {
            return None;
        };
        self.0.trim_matches([' ', '\t']).is_empty().then_some(map)
    }
}
pub fn quote(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars() {
        match c {
            '"' | '\\' => {
                out.push('\\');
                out.push(c)
            }
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if c.is_control() => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

impl Value {
    pub fn json(&self) -> String {
        match self {
            Self::Bool(b) => b.to_string(),
            Self::Number(n) => n.to_string(),
            Self::Text(s) => quote(s),
            Self::List(items) => format!(
                "[{}]",
                items.iter().map(|s| quote(s)).collect::<Vec<_>>().join(",")
            ),
            Self::Map(map) => format!(
                "{{{}}}",
                map.iter()
                    .map(|(key, v)| format!("{}:{}", quote(key), v.json()))
                    .collect::<Vec<_>>()
                    .join(",")
            ),
        }
    }
}
