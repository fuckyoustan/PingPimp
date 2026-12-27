//! sysctl batch I/O, /proc/net/snmp retransmission counters, binary
//! availability and boot misc cleanups - the inline shell snippets that
//! used to cost one (or five) root-shell round-trips each.

use crate::util::{
    is_ctl_path, list_dir_names, path_exists, read_trim, run_quiet, tool_path, write_sys,
};
use std::fs;

/// `sysctl-read <key>...`: one round-trip for every key.
/// Output contract of the old generated script: `V <key> <value>` lines,
/// missing keys absent (well: `MISS <key>` lines, which the callers count).
pub fn cmd_sysctl_read(args: &[&str]) -> i32 {
    for key in args {
        if !is_ctl_path(key) {
            println!("MISS {key}");
            continue;
        }
        match read_trim(key) {
            Some(v) => println!("V {key} {v}"),
            None => println!("MISS {key}"),
        }
    }
    0
}

/// `sysctl-write <key>=<value>...`: writes every pair in one process, then
/// reports `MISS <key>` lines. Exit 1 when any write failed, so callers
/// checking `ok` keep their old semantics.
pub fn cmd_sysctl_write(args: &[&str]) -> i32 {
    let mut failed = 0;
    for pair in args {
        let (key, value) = match pair.split_once('=') {
            Some((k, v)) if !k.is_empty() => (k, v),
            _ => {
                println!("MISS {pair}");
                failed += 1;
                continue;
            }
        };
        if !valid_sysctl_path(key) || !write_sys(key, value) {
            println!("MISS {key}");
            failed += 1;
        }
    }
    if failed > 0 {
        1
    } else {
        0
    }
}

fn valid_sysctl_path(key: &str) -> bool {
    key.strip_prefix("/proc/sys/net/").is_some_and(|rest| {
        !rest.is_empty()
            && rest
                .split('/')
                .all(|p| !p.is_empty() && p != "." && p != "..")
    })
}

/// `retrans`: OutSegs/RetransSegs of /proc/net/snmp. The caller keeps the
/// previous values and computes the share itself.
pub fn cmd_retrans() -> i32 {
    let text = read_trim("/proc/net/snmp").unwrap_or_default();
    let (out, re) = parse_snmp_tcp(&text).unwrap_or((0, 0));
    println!("out={out} re={re}");
    0
}

/// Pure: header line + values line of "Tcp:".
pub fn parse_snmp_tcp(text: &str) -> Option<(u64, u64)> {
    let mut header: Option<&str> = None;
    for line in text.lines() {
        if !line.starts_with("Tcp:") {
            continue;
        }
        match header {
            None => header = Some(line),
            Some(h) => {
                let h: Vec<&str> = h.split_whitespace().collect();
                let v: Vec<&str> = line.split_whitespace().collect();
                let oi = h.iter().position(|x| *x == "OutSegs")?;
                let ri = h.iter().position(|x| *x == "RetransSegs")?;
                return Some((v.get(oi)?.parse().ok()?, v.get(ri)?.parse().ok()?));
            }
        }
    }
    None
}

/// `bincheck`: which root binaries this ROM ships (`OK b` / `MISSING b`).
pub fn cmd_bincheck() -> i32 {
    for tool in ["iw", "ethtool", "tc", "sysctl", "awk", "iptables", "ip"] {
        if tool_path(tool).is_some() {
            println!("OK {tool}");
        } else {
            println!("MISSING {tool}");
        }
    }
    0
}

/// `bootmisc`: boot-time cleanups only. tcpdump/cnss_diag stops and WLAN
/// log clearing; see boot_misc.sh for what is deliberately NOT touched.
pub fn cmd_bootmisc() -> i32 {
    for svc in ["tcpdump", "vendor.tcpdump", "cnss_diag", "vendor.cnss_diag"] {
        let _ = run_quiet("stop", &[svc]);
    }
    if path_exists("/data/vendor/wlan_logs") {
        for name in list_dir_names("/data/vendor/wlan_logs") {
            let p = format!("/data/vendor/wlan_logs/{name}");
            let _ = fs::remove_file(&p).or_else(|_| fs::remove_dir_all(&p));
        }
        println!("WLANLOGS cleared");
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn snmp_parse() {
        let text = "Ip: Forwarding DefaultTTL InReceives ...\n\nTcp: RtoAlgorithm RtoMin RtoMax MaxConn ActiveOpens OutSegs RetransSegs\n\nTcp: 1 200 120000 -1 12345 678901 234\n\nUdp: InDatagrams ...\n";
        assert_eq!(parse_snmp_tcp(text), Some((678901, 234)));
    }

    #[test]
    fn snmp_missing_columns() {
        let text = "Tcp: RtoAlgorithm RtoMin\nTcp: 1 200\n";
        assert_eq!(parse_snmp_tcp(text), None);
    }

    #[test]
    fn snmp_single_line() {
        assert_eq!(parse_snmp_tcp("Tcp: only header"), None);
    }

    #[test]
    fn sysctl_write_arg_parsing_shape() {
        // The pair split is exercised through split_once on plain strings.
        assert_eq!("a=b".split_once('='), Some(("a", "b")));
        assert_eq!("novalue".split_once('='), None);
    }

    #[test]
    fn malformed_sysctl_write_is_not_successful() {
        assert_eq!(cmd_sysctl_write(&["missing-separator", "=1"]), 1);
    }

    #[test]
    fn sysctl_write_rejects_regular_files() {
        let path = std::env::temp_dir().join(format!("pingtweak-write-{}", std::process::id()));
        fs::write(&path, "original").unwrap();
        let pair = format!("{}=changed", path.display());
        let result = cmd_sysctl_write(&[&pair]);
        let actual = fs::read_to_string(&path).unwrap();
        fs::remove_file(path).unwrap();
        assert_eq!(actual, "original");
        assert_eq!(result, 1);
    }
}
