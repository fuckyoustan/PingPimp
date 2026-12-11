//! ipv6.sh, natively. Reversible by construction:
//!  - the protocol of every APN row we rewrite is backed up once
//!    (/data/local/tmp/pingpimp_apn_backup), and "on" restores those values
//!    instead of blindly forcing IPV4V6 everywhere;
//!  - IMS and emergency APNs are never rewritten, so VoLTE and emergency
//!    registration survive on any carrier;
//!  - an IPv6-only carrier refuses the change (forcing IPv4 there would
//!    switch mobile data off completely);
//!  - lo keeps ::1 (loopback IPv6 stays functional);
//!  - a live SoftAP forces the sysctl-only path: rewriting the carrier APN
//!    and cycling airplane mode under an active hotspot tears it down.

use crate::tweaks::iw_interfaces;
use crate::util::{read_backup, run_quiet, write_backup, write_sys};
use std::thread::sleep;
use std::time::Duration;

const BACKUP: &str = "/data/local/tmp/pingpimp_apn_backup";

pub fn cmd_ipv6(args: &[&str]) -> i32 {
    let mode = args.first().copied().unwrap_or("off");
    let scope = args.get(1).copied().unwrap_or("live");
    let disable = mode != "on";

    // --- SoftAP detection (iw missing => no APs known, as in the script) --
    let iw = iw_interfaces();
    let aps_active = iw.aps.len() > 0 && iw.has_iw;

    // --- IPv6-only carrier guard (both paths) ----------------------------
    if disable && carrier_is_v6_only() {
        println!("IPV6ONLY");
        return 0;
    }

    // --- sysctl part ------------------------------------------------------
    let v = if disable { "1" } else { "0" };
    let _ = write_sys("/proc/sys/net/ipv6/conf/all/disable_ipv6", v);
    let _ = write_sys("/proc/sys/net/ipv6/conf/default/disable_ipv6", v);
    if !disable {
        // Heal devices where an earlier build had disabled loopback IPv6.
        let _ = write_sys("/proc/sys/net/ipv6/conf/lo/disable_ipv6", "0");
    }

    // --- APN + re-attach part (live path only, never under a live SoftAP) -
    if scope == "boot" || aps_active {
        if aps_active && scope != "boot" {
            println!("APACTIVE");
        }
        return 0;
    }

    if disable {
        // Snapshot the original protocols once, before the first rewrite.
        let existing = read_backup(BACKUP).unwrap_or_default();
        if existing.trim().is_empty() {
            let rows = run_quiet(
                "content",
                &[
                    "query",
                    "--uri",
                    "content://telephony/carriers",
                    "--projection",
                    "_id,protocol,roaming_protocol",
                ],
            )
            .map(|(_, s)| {
                s.lines()
                    .filter(|l| l.contains("Row:"))
                    .map(|l| l.to_string())
                    .collect::<Vec<_>>()
                    .join("\n")
            })
            .unwrap_or_default();
            let _ = write_backup(BACKUP, &rows);
        }
        // Only data APNs: IMS (VoLTE) and emergency rows keep their protocol.
        let _ = run_quiet(
            "content",
            &[
                "update",
                "--uri",
                "content://telephony/carriers",
                "--bind",
                "protocol:s:IP",
                "--bind",
                "roaming_protocol:s:IP",
                "--where",
                "type IS NOT NULL AND type NOT LIKE '%ims%' AND type NOT LIKE '%emergency%'",
            ],
        );
    } else {
        let backup = read_backup(BACKUP).unwrap_or_default();
        if !backup.trim().is_empty() {
            for line in backup.lines() {
                let Some(row) = parse_apn_row(line) else { continue };
                let argv = restore_argv(&row);
                if argv.is_empty() {
                    continue; // nothing (valid) to restore for this row
                }
                let argv: Vec<&str> = argv.iter().map(|s| s.as_str()).collect();
                let _ = run_quiet("content", &argv);
            }
        }
    }

    // --- Re-attach: airplane cycle (Android 11+; older ROMs get a hint) --
    let enabled = run_quiet(
        "cmd",
        &["connectivity", "airplane-mode", "enable"],
    )
    .map(|(c, _)| c == 0)
    .unwrap_or(false);
    if enabled {
        sleep(Duration::from_millis(1000));
        let _ = run_quiet("cmd", &["connectivity", "airplane-mode", "disable"]);
    } else {
        println!("CYCLE_SKIPPED");
    }
    0
}

/// The .sh awk: every data APN is protocol=IPV6 and none is mixed
/// (IP/IPV4V6/PPP/NULL). Case-sensitive, unanchored - kept identical.
pub fn carrier_is_v6_only() -> bool {
    let out = run_quiet(
        "content",
        &[
            "query",
            "--uri",
            "content://telephony/carriers",
            "--projection",
            "protocol,type",
        ],
    )
    .map(|(_, s)| s)
    .unwrap_or_default();
    apn_lines_say_v6_only(&out)
}

pub fn apn_lines_say_v6_only(text: &str) -> bool {
    let mut v6 = false;
    let mut mixed = false;
    for line in text.lines() {
        if line.contains("ims") || line.contains("emergency") {
            continue;
        }
        if line.contains("protocol=IPV6") {
            v6 = true;
            continue;
        }
        if line.contains("protocol=IP,")
            || line.contains("IPV4V6")
            || line.contains("PPP")
            || line.contains("NULL")
        {
            mixed = true;
        }
    }
    v6 && !mixed
}

/// Protocols Android knows for an APN. The backup file sits in a
/// shell-writable directory, so nothing else is ever sent to the provider.
const PROTOCOLS: &[&str] = &["IP", "IPV6", "IPV4V6", "PPP"];

fn valid_proto(v: &str) -> bool {
    PROTOCOLS.contains(&v)
}

/// argv for `content update` that restores one row, or empty when the row has
/// no valid id or nothing valid to restore. Each `--bind` and its value are
/// separate arguments: the old code passed "--bind protocol:s:IP" as ONE
/// argument, which `content` rejects, so the restore never took effect.
pub fn restore_argv(row: &ApnRow) -> Vec<String> {
    if row.id.is_empty() || row.id.len() > 9 || !row.id.bytes().all(|b| b.is_ascii_digit()) {
        return Vec::new();
    }
    let mut argv: Vec<String> = Vec::new();
    if let Some(p) = row.proto.as_deref().filter(|p| valid_proto(p)) {
        argv.push("--bind".into());
        argv.push(format!("protocol:s:{p}"));
    }
    if let Some(r) = row.roam.as_deref().filter(|r| valid_proto(r)) {
        argv.push("--bind".into());
        argv.push(format!("roaming_protocol:s:{r}"));
    }
    if argv.is_empty() {
        return argv;
    }
    let mut full: Vec<String> = vec![
        "update".into(),
        "--uri".into(),
        format!("content://telephony/carriers/{}", row.id),
    ];
    full.extend(argv);
    full
}

pub struct ApnRow {
    pub id: String,
    pub proto: Option<String>,
    pub roam: Option<String>,
}

/// "Row: 12 _id=12, protocol=IPV4V6, roaming_protocol=IP" -> fields.
/// Values of "NULL" or empty are dropped, exactly like the script's guards.
pub fn parse_apn_row(line: &str) -> Option<ApnRow> {
    if !line.contains("_id=") {
        return None;
    }
    let id = after_first(line, "_id=").split(',').next().unwrap_or("").to_string();
    let proto = after_first(line, "protocol=").split(',').next().unwrap_or("").to_string();
    let roam = after_first(line, "roaming_protocol=")
        .split(',')
        .next()
        .unwrap_or("")
        .to_string();
    let clean = |v: String| -> Option<String> {
        let t = v.trim();
        if t.is_empty() || t == "NULL" {
            None
        } else {
            Some(t.to_string())
        }
    };
    Some(ApnRow {
        id,
        proto: clean(proto),
        roam: clean(roam),
    })
}

fn after_first<'a>(line: &'a str, marker: &str) -> &'a str {
    match line.find(marker) {
        Some(at) => &line[at + marker.len()..],
        None => "",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn v6_only_carrier() {
        let text = "Row: 0 protocol=IPV6, type=default, apn=internet\nRow: 1 protocol=IPV6, type=default, apn=internet2\n";
        assert!(apn_lines_say_v6_only(text));
    }

    #[test]
    fn mixed_carrier() {
        let text = "Row: 0 protocol=IPV6, type=default\nRow: 1 protocol=IP, type=mms\n";
        assert!(!apn_lines_say_v6_only(text));
    }

    #[test]
    fn ims_rows_are_ignored() {
        // An IMS APN with IPV4V6 must not make the carrier "mixed".
        let text = "Row: 0 protocol=IPV6, type=default\nRow: 2 protocol=IPV4V6, type=ims\n";
        assert!(apn_lines_say_v6_only(text));
    }

    #[test]
    fn empty_means_no() {
        assert!(!apn_lines_say_v6_only(""));
        assert!(!apn_lines_say_v6_only("Row: 0 protocol=IP, type=default"));
    }

    #[test]
    fn apn_row_parse() {
        let row = parse_apn_row("Row: 12 _id=12, protocol=IPV4V6, roaming_protocol=IP").unwrap();
        assert_eq!(row.id, "12");
        assert_eq!(row.proto.as_deref(), Some("IPV4V6"));
        assert_eq!(row.roam.as_deref(), Some("IP"));
    }

    #[test]
    fn apn_row_null_and_tail() {
        let row = parse_apn_row("Row: 7 _id=7, protocol=NULL, roaming_protocol=IPV6").unwrap();
        assert_eq!(row.id, "7");
        assert_eq!(row.proto, None);
        assert_eq!(row.roam.as_deref(), Some("IPV6"));
        // no comma: value runs to end of line
        let row2 = parse_apn_row("Row: 8 _id=8, protocol=IP").unwrap();
        assert_eq!(row2.roam, None);
        assert_eq!(row2.proto.as_deref(), Some("IP"));
    }

    #[test]
    fn restore_argv_is_separate_args() {
        let row = parse_apn_row("Row: 12 _id=12, protocol=IPV4V6, roaming_protocol=IP").unwrap();
        assert_eq!(
            restore_argv(&row),
            vec![
                "update",
                "--uri",
                "content://telephony/carriers/12",
                "--bind",
                "protocol:s:IPV4V6",
                "--bind",
                "roaming_protocol:s:IP"
            ]
        );
    }

    #[test]
    fn forged_rows_yield_nothing() {
        for line in [
            "Row: 1 _id=../../x, protocol=IP",
            "Row: 1 _id=1/../2, protocol=IP",
            "Row: 1 _id=1, protocol=IP;reboot",
            "Row: 1 _id=1, protocol=evil, roaming_protocol=also",
            "Row: 1 _id=, protocol=IP",
            "Row: 1 _id=12345678901, protocol=IP",
        ] {
            let row = parse_apn_row(line).unwrap();
            assert!(restore_argv(&row).is_empty(), "{line}");
        }
    }

    #[test]
    fn non_row_lines_rejected() {
        assert!(parse_apn_row("garbage").is_none());
    }
}
