use super::*;
use Value::*;

impl Settings {
    pub fn from_legacy(old: &Object) -> io::Result<Self> {
        let defaults=Parser(r#"{"auto":false,"res":true,"preset":"default","dnsManual":"default","dnsWifi":"default","dnsMobile":"default","ipv6Mode":"system","tcpAlgo":"","isolated":[],"boosted":[]}"#).object().unwrap();
        let mut s = Self {
            values: defaults,
            has_preferences: false,
            revision: 0,
            boot_id: String::new(),
            running: false,
        };
        if old.contains_key("schema") {
            let (
                Some(Number(3)),
                Some(Map(values)),
                Some(Bool(configured)),
                Some(Number(rev)),
                Some(Text(boot)),
                Some(Bool(running)),
            ) = (
                old.get("schema"),
                old.get("settings"),
                old.get("configured"),
                old.get("revision"),
                old.get("boot"),
                old.get("running"),
            )
            else {
                return Err(invalid());
            };
            s.patch(values)?;
            s.has_preferences = *configured;
            s.revision = *rev;
            s.boot_id = boot.clone();
            s.running = *running;
            return Ok(s);
        }
        let mut patch = Object::new();
        if let Some(v) = old.get("res") {
            patch.insert("res".into(), v.clone());
        }
        if let Some(v) = old.get("appfirewall") {
            patch.insert("isolated".into(), v.clone());
        }
        if let Some(Map(auto)) = old.get("smartauto") {
            if let Some(v) = auto.get("saved") {
                patch.insert("auto".into(), v.clone());
            }
            if let Some(Map(t)) = auto.get("tweaks") {
                for (key, v) in t {
                    if s.values.contains_key(key) || TOGGLES.contains(&key.as_str()) {
                        patch.insert(key.clone(), v.clone());
                    }
                }
            }
        }
        for (key, value) in patch {
            if s.values.get(&key) != Some(&value) {
                if s.patch(&Object::from([(key.clone(), value)])).is_err() {
                    eprintln!("Ignoring invalid legacy preference: {key}");
                }
            }
        }
        Ok(s)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn old_automatic_defaults_remain_unconfigured() {
        let m=Parser(r#"{"res":true,"smartauto":{"saved":false,"tweaks":{"apps":{},"preset":"default","game":["x"]}}}"#).object().unwrap();
        let mut s = Settings::from_legacy(&m).unwrap();
        assert!(!s.has_preferences);
        s.patch(&Parser(r#"{"nic":false}"#).object().unwrap())
            .unwrap();
        assert!(s.has_preferences && !s.values.contains_key("irq"));
        s.boot_id = "one".into();
        let loaded = Settings::from_legacy(&Parser(&s.encode()).object().unwrap()).unwrap();
        assert_eq!(loaded, s);
        assert!(!Activation::resume(&loaded, "one").active);
        assert!(Activation::resume(&loaded, "two").active);
    }
}
