use super::*;

fn decode(key: &str, v: &str) -> io::Result<Vec<String>> {
    let absent = matches!(v, "null" | "");
    let action = match key {
        "policy" if matches!(v, "0" | "1") => {
            vec!["policy", if v == "1" { "true" } else { "false" }]
        }
        "set-scan-always-available" | "set-verbose-logging" if matches!(v, "0" | "1") => {
            vec!["wifi", key, if v == "1" { "enabled" } else { "disabled" }]
        }
        key if !invoke_key_invalid(key) => {
            if absent {
                vec!["settings", "delete", key]
            } else if match key {
                "private_dns_mode" => matches!(v, "off" | "opportunistic" | "hostname"),
                "private_dns_specifier" => archconfig::hostname(v),
                "ingress_rate_limit_bytes_per_second" => v.parse::<i64>().is_ok_and(|n| n >= -1),
                _ => matches!(v, "0" | "1"),
            } {
                vec!["settings", "put", key, v]
            } else {
                return Err(invalid());
            }
        }
        _ => {
            let valid = if key == archconfig::TCP {
                archconfig::algorithm(v)
            } else {
                (presets::KEYS.contains(&key) || archconfig::CT.contains(&key))
                    && v.split_whitespace().count()
                        == if matches!(
                            key.rsplit('/').next(),
                            Some("tcp_rmem" | "tcp_wmem" | "tcp_mem")
                        ) {
                            3
                        } else {
                            1
                        }
                    && v.split_whitespace().all(|n| n.parse::<i64>().is_ok())
            };
            let pair = format!("{key}={v}");
            if !valid || !safe_pair(&pair) {
                return Err(invalid());
            }
            return Ok(vec!["sysctl-write".into(), pair]);
        }
    };
    Ok(action.into_iter().map(String::from).collect())
}

pub(super) fn conflict(path: &Path) -> bool {
    path.with_extension("conflict").exists()
}

pub(super) fn import(path: &Path, data: &Object) -> io::Result<()> {
    let mut undo = originals(path)?;
    let source = path.with_extension("legacy");
    let mut saved = match fs::read_to_string(&source) {
        Ok(s) => Parser(&s).object().ok_or_else(invalid)?,
        Err(e) if e.kind() == io::ErrorKind::NotFound => Object::new(),
        Err(e) => return Err(e),
    };
    let mut ambiguous = false;
    for (key, value) in data {
        let Value::Text(v) = value else {
            return Err(invalid());
        };
        let action = decode(key, v)?;
        if let Some(previous) = saved.get(key) {
            ambiguous |= previous != value;
        } else {
            saved.insert(key.clone(), value.clone());
            undo.insert(key.clone(), Value::List(action));
        }
    }
    if ambiguous || conflict(path) {
        if !conflict(path) {
            persist(
                &path.with_extension("conflict"),
                &Value::Map(data.clone()).json(),
            )?;
        }
        return Err(invalid());
    }
    // The app's pre-daemon snapshot predates the daemon's first capture. A lost ack must not re-arm a restored key.
    persist(&path.with_extension("undo"), &Value::Map(undo).json())?;
    persist(&source, &Value::Map(saved).json())
}
