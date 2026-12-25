use super::*;
use policy::Action;

#[derive(Default)]
pub struct Report {
    pub applied: Vec<String>,
    pub skipped: Vec<String>,
    pub failed: Vec<String>,
}
enum Outcome {
    Done,
    Skip,
    Fail,
}
use Outcome::*;

pub fn reconcile(path: &Path, actions: &[Action]) -> Report {
    let mut report = Report::default();
    for a in actions {
        let list = match feature(path, a) {
            Ok(Done) => &mut report.applied,
            Ok(Skip) => &mut report.skipped,
            _ => &mut report.failed,
        };
        list.push(a.id.into());
    }
    report
}
fn result(ok: bool) -> Outcome {
    if ok {
        Done
    } else {
        Fail
    }
}
pub(super) fn conntrack_limit(original: Option<&str>) -> Option<u32> {
    original?
        .parse::<u32>()
        .ok()
        .filter(|&n| n > 0)
        .map(|n| n.saturating_mul(2).clamp(65536, i32::MAX as u32))
}

pub(super) fn driver_skipped(verb: &str, r: &ResultLine) -> bool {
    verb == "tc"
        && matches!(
            r.1.split_whitespace().next(),
            Some("MQROOT" | "NOTSHAPABLE" | "NOIFACE")
        )
}

fn feature(path: &Path, a: &Action) -> io::Result<Outcome> {
    let value = a.value.as_str();
    let call = |verb: &str, args: &[&str]| {
        let r = tracked(path, verb, args);
        restored(verb, &r)
            && !matches!(
                r.1.split_whitespace().next(),
                Some(
                    "SKIP"
                        | "IPV6ONLY"
                        | "NOIFACE"
                        | "NOTSHAPABLE"
                        | "MQROOT"
                        | "QDISCFAIL"
                        | "QDISCROLLBACK"
                )
            )
            && !r.1.contains("Unknown command")
    };
    let undo = |keys: &[&str]| undo_actions(path, |k| keys.contains(&k));
    if value == "off" {
        match a.id {
            "net_state" => undo(&[
                "set-scan-always-available",
                "set-verbose-logging",
                "netstats_enabled",
            ]),
            "saver" => undo(&["policy", "ingress_rate_limit_bytes_per_second"]),
            "conntrack" => undo(&archconfig::CT),
            _ => undo(&[a.id]),
        }?;
        return Ok(Done);
    }
    Ok(match a.id {
        "preset" => {
            if value == "default" {
                undo_actions(path, |key| {
                    presets::KEYS.contains(&key) || key == "force-low-latency-mode"
                })?;
                return Ok(Done);
            }
            let mut pairs = vec![];
            for (k, v) in presets::KEYS
                .into_iter()
                .zip(presets::row(value).ok_or_else(invalid)?)
            {
                if let Some(actual) = crate::util::read_trim(k) {
                    if actual.split_whitespace().ne(v.split_whitespace()) {
                        pairs.push(format!("{k}={v}"));
                    }
                }
            }
            if !pairs.is_empty()
                && !call(
                    "sysctl-write",
                    &pairs.iter().map(String::as_str).collect::<Vec<_>>(),
                )
            {
                return Ok(Fail);
            }
            if call(
                "wifi",
                &[
                    "force-low-latency-mode",
                    if presets::low_latency(value) {
                        "enabled"
                    } else {
                        "disabled"
                    },
                ],
            ) {
                Done
            } else {
                Skip
            }
        }
        "tcp" => {
            if value.is_empty() {
                undo(&[archconfig::TCP])?;
                return Ok(Done);
            }
            let available =
                crate::util::read_trim("/proc/sys/net/ipv4/tcp_available_congestion_control")
                    .unwrap_or_default();
            let options = match value.strip_prefix("auto:") {
                Some("game") => "westwood bbr cubic",
                Some("download" | "streaming") => "bbr cubic reno",
                Some(_) => "cubic bbr reno",
                None => value,
            };
            result(options.split_whitespace().any(|algo| {
                available.split_whitespace().any(|s| s == algo)
                    && call("sysctl-write", &[&format!("{}={algo}", archconfig::TCP)])
            }))
        }
        "ipv6" => {
            if value == "defer" {
                return Ok(if originals(path)?.contains_key("ipv6") {
                    Fail
                } else {
                    Skip
                });
            }
            if value != "disable" {
                undo(&["ipv6"])?;
            }
            if value != "optimize" {
                undo(&["ipv6opt"])?;
            }
            match value {
                "disable" => result(call(
                    "ipv6",
                    &[
                        "off",
                        if originals(path)?.contains_key("ipv6")
                            && path.with_file_name("apn_backup").exists()
                        {
                            "boot"
                        } else {
                            "live"
                        },
                    ],
                )),
                "optimize" => result(call("ipv6opt", &["on"])),
                _ => Done,
            }
        }
        "dns" => match value {
            "default" => {
                undo(&["private_dns_specifier", "private_dns_mode"])?;
                Done
            }
            "relax:" => result(
                call("settings", &["put", "private_dns_mode", "opportunistic"])
                    && call("settings", &["delete", "private_dns_specifier"]),
            ),
            _ => result(
                call("settings", &["put", "private_dns_specifier", value])
                    && call("settings", &["put", "private_dns_mode", "hostname"]),
            ),
        },
        "net_state" => result(
            call("wifi", &["set-scan-always-available", "disabled"])
                & call("wifi", &["set-verbose-logging", "disabled"])
                & call("settings", &["put", "netstats_enabled", "0"]),
        ),
        "saver" => result(
            call("policy", &["true"])
                && (!crate::util::prop("ro.build.version.sdk")
                    .parse::<u32>()
                    .is_ok_and(|n| n >= 33)
                    || call(
                        "settings",
                        &["put", "ingress_rate_limit_bytes_per_second", "1048576"],
                    )),
        ),
        "conntrack" => {
            let key = archconfig::CT[0];
            let current = match originals(path)?.get(key) {
                Some(Value::List(row)) => row
                    .last()
                    .and_then(|v| v.split_once('='))
                    .map(|(_, v)| v.to_string()),
                _ => crate::util::read_trim(key),
            };
            let limit = conntrack_limit(current.as_deref()).ok_or_else(invalid)?;
            result(call("sysctl-write", &[&format!("{key}={limit}")]))
        }
        "link" => {
            let iface = &a.iface;
            if invoke("route", &[]).1 != *iface {
                return Ok(Fail);
            }
            let current =
                |field: &str| crate::util::read_trim(&format!("/sys/class/net/{iface}/{field}"));
            let mtu_ok = a.target == 0
                || current("mtu").as_deref() == Some(&a.target.to_string())
                || call("setlink", &[iface, "mtu", &a.target.to_string()]);
            result(
                mtu_ok
                    && (current("tx_queue_len").as_deref() == Some(value)
                        || call("setlink", &[iface, "txqlen", value])),
            )
        }
        "tc" => {
            let (limit, flows) = if value.starts_with("weak") {
                ("256", "32")
            } else {
                ("1024", "1024")
            };
            let response = tracked(
                path,
                "tc",
                &[
                    if value.ends_with("game") {
                        "game"
                    } else {
                        "default"
                    },
                    limit,
                    flows,
                ],
            );
            if driver_skipped("tc", &response) {
                Skip
            } else {
                result(restored("tc", &response) && !response.1.starts_with("QDISC"))
            }
        }
        "hardware" => result(call("hwtweak", &[])),
        "nic" | "wifips" => result(call(a.id, &["off"])),
        "irq" => result(call("irq", &["pin"])),
        "ksoft" | "rtboost" => result(call(a.id, &["boost"])),
        "apps" => rules(path, value)?,
        _ => Fail,
    })
}

pub fn obsolete(old: &[String], desired: &[String]) -> Vec<String> {
    old.iter()
        .filter(|k| !desired.contains(k))
        .cloned()
        .collect()
}
fn rules(path: &Path, value: &str) -> io::Result<Outcome> {
    let (isolated, boosted) = value.split_once('|').ok_or_else(invalid)?;
    let old: Vec<_> = originals(path)?
        .into_keys()
        .filter(|k| {
            k.split_once(':')
                .is_some_and(|(t, _)| matches!(t, "isolate" | "mark" | "dscp"))
        })
        .collect();
    let mut desired = vec![];
    if value != "|" {
        let (code, users) = invoke("users", &[]);
        let ids: Vec<_> = users
            .lines()
            .filter_map(|l| {
                l.split_once("UserInfo{")?
                    .1
                    .split_once(':')?
                    .0
                    .parse::<u32>()
                    .ok()
            })
            .collect();
        if code != 0 || ids.is_empty() {
            return Ok(Fail);
        }
        let boost = if !boosted.is_empty() && invoke("dscp", &[]).0 == 0 {
            "dscp"
        } else {
            "mark"
        };
        for id in ids {
            let (code, rows) =
                observe::system("pm", &["list", "packages", "-U", "--user", &id.to_string()]);
            if code != 0 || !rows.contains(" uid:") {
                return Ok(Fail);
            }
            for (pkg, uid) in rows
                .lines()
                .filter_map(|l| l.strip_prefix("package:")?.split_once(" uid:"))
            {
                let Ok(uid) = uid.trim().parse::<u32>() else {
                    continue;
                };
                if uid % 100000 < 10000 {
                    continue;
                }
                for (list, kind) in [(isolated, "isolate"), (boosted, boost)] {
                    if list.split(',').any(|p| p == pkg) {
                        desired.push(format!("{kind}:{uid}"));
                    }
                }
            }
        }
    }
    let remove = obsolete(&old, &desired);
    undo_actions(path, |key| remove.iter().any(|k| k == key))?;
    let mut ok = true;
    for key in desired {
        let (kind, uid) = key.split_once(':').ok_or_else(invalid)?;
        ok &= tracked(path, "firewall", &["ensure", kind, uid]).0 == 0;
    }
    Ok(result(ok))
}
