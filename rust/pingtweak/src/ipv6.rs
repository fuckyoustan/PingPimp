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
use crate::util::{read_backup, run_capture, run_quiet, write_backup, write_sys};
#[cfg(test)]
use std::fs;
use std::thread::sleep;
use std::time::Duration;

const BACKUP: &str = "/data/local/tmp/pingpimp_apn_backup";
const DATA_APNS: &str =
    "type IS NOT NULL AND type NOT LIKE '%ims%' AND type NOT LIKE '%emergency%'";
/** IDs per provider call; keeps one argument far below the kernel limit. */
const APN_CHUNK: usize = 500;
const EMPTY_APN_BACKUP: &str = "PINGPIMP_APN_BACKUP_V1\n";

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

    let live = scope != "boot" && !aps_active;
    if live && disable && !ensure_apn_backup(BACKUP, query_apns) {
        println!("BACKUP_FAILED");
        return 1;
    }
    if live && !disable && read_backup(BACKUP).is_err() {
        println!("BACKUP_FAILED");
        return 1;
    }
    // --- sysctl part ------------------------------------------------------
    let mut failed = write_ipv6_state(disable, write_sys);
    let mut total = 3;
    if !live {
        if aps_active && scope != "boot" {
            println!("APACTIVE");
        }
        println!("RESULT {failed} {total}");
        return i32::from(failed > 0);
    }

    // --- APN + re-attach part (live path only, never under a live SoftAP) -
    if scope == "boot" || aps_active {
        if aps_active && scope != "boot" {
            println!("APACTIVE");
        }
        println!("RESULT {failed} {total}");
        return i32::from(failed > 0);
    }

    let (apn_failed, apn_total) = match update_apns(BACKUP, disable, run_content) {
        Ok(counts) => counts,
        Err(()) => {
            println!("BACKUP_FAILED");
            return 1;
        }
    };
    failed += apn_failed;
    total += apn_total;
    // --- Re-attach: airplane cycle (Android 11+; older ROMs get a hint) --
    if failed == 0 {
        let (cycle_failed, cycle_total) =
            reattach(run_quiet, || sleep(Duration::from_millis(1000)));
        failed += cycle_failed;
        total += cycle_total;
    }
    println!("RESULT {failed} {total}");
    i32::from(failed > 0)
}

fn query_apns() -> Option<(i32, String)> {
    run_content(
        "content",
        &[
            "query",
            "--uri",
            "content://telephony/carriers",
            "--projection",
            "_id,protocol,roaming_protocol",
            "--where",
            DATA_APNS,
        ],
    )
}

// Android's content CLI can report a provider exception on stderr while
// exiting zero. Such a command cannot establish a trustworthy snapshot/update.
fn run_content(cmd: &str, args: &[&str]) -> Option<(i32, String)> {
    let (code, stdout, stderr) = run_capture(cmd, args)?;
    Some((if stderr.trim().is_empty() { code } else { 1 }, stdout))
}

fn update_apns(
    path: &str,
    disable: bool,
    mut run: impl FnMut(&str, &[&str]) -> Option<(i32, String)>,
) -> Result<(usize, usize), ()> {
    let Some(body) = read_backup(path).map_err(|_| ())? else {
        return if disable { Err(()) } else { Ok((0, 0)) };
    };
    let rows = backup_rows(&body).ok_or(())?;
    // Rows that need the same values are written by one provider call.
    let mut groups: Vec<(Option<&str>, Option<&str>, Vec<&ApnRow>)> = Vec::new();
    for row in &rows {
        let (proto, roam) = if disable {
            (Some("IP"), Some("IP"))
        } else {
            (row.proto.as_deref(), row.roam.as_deref())
        };
        match groups.iter_mut().find(|g| g.0 == proto && g.1 == roam) {
            Some(group) => group.2.push(row),
            None => groups.push((proto, roam, vec![row])),
        }
    }
    let mut failed = 0;
    for (proto, roam, group) in groups {
        for chunk in group.chunks(APN_CHUNK) {
            // AOSP permits selections on the collection URI, not on a row URI.
            // Restrict the selection to saved IDs and protect IMS/emergency rows.
            let ids: Vec<&str> = chunk.iter().map(|row| row.id.as_str()).collect();
            let selection = format!("_id IN ({}) AND {DATA_APNS}", ids.join(","));
            let mut args = if disable {
                vec![
                    "update".into(),
                    "--uri".into(),
                    "content://telephony/carriers".into(),
                    "--bind".into(),
                    "protocol:s:IP".into(),
                    "--bind".into(),
                    "roaming_protocol:s:IP".into(),
                ]
            } else {
                restore_args(chunk[0])
            };
            args.extend(["--where".into(), selection.clone()]);
            let argv: Vec<&str> = args.iter().map(String::as_str).collect();
            let current = if matches!(run("content", &argv), Some((0, _))) {
                match run(
                    "content",
                    &[
                        "query",
                        "--uri",
                        "content://telephony/carriers",
                        "--projection",
                        "_id,protocol,roaming_protocol",
                        "--where",
                        &selection,
                    ],
                ) {
                    Some((0, body)) => body.lines().filter_map(parse_apn_row).collect(),
                    _ => Vec::new(),
                }
            } else {
                Vec::new()
            };
            let current: std::collections::HashMap<&str, &ApnRow> =
                current.iter().map(|row: &ApnRow| (row.id.as_str(), row)).collect();
            let missed = chunk
                .iter()
                .filter(|row| {
                    !current.get(row.id.as_str()).is_some_and(|now| {
                        now.proto.as_deref() == proto && now.roam.as_deref() == roam
                    })
                })
                .count();
            if missed > 0 {
                println!("MISS APN {missed} rows");
                failed += missed;
            }
        }
    }
    Ok((failed, rows.len()))
}
fn reattach(
    mut run: impl FnMut(&str, &[&str]) -> Option<(i32, String)>,
    pause: impl FnOnce(),
) -> (usize, usize) {
    if !matches!(
        run("cmd", &["connectivity", "airplane-mode", "enable"]),
        Some((0, _))
    ) {
        println!("CYCLE_SKIPPED");
        return (0, 0);
    }
    pause();
    if matches!(
        run("cmd", &["connectivity", "airplane-mode", "disable"]),
        Some((0, _))
    ) {
        (0, 1)
    } else {
        println!("MISS AIRPLANE_RESTORE");
        (1, 1)
    }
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

pub struct ApnRow {
    pub id: String,
    pub proto: Option<String>,
    pub roam: Option<String>,
}

fn write_ipv6_state(disable: bool, mut write: impl FnMut(&str, &str) -> bool) -> usize {
    let v = if disable { "1" } else { "0" };
    // conf/all propagates to loopback too; always heal ::1 afterwards.
    let mut failed = 0;
    for (path, value) in [
        ("/proc/sys/net/ipv6/conf/all/disable_ipv6", v),
        ("/proc/sys/net/ipv6/conf/default/disable_ipv6", v),
        ("/proc/sys/net/ipv6/conf/lo/disable_ipv6", "0"),
    ] {
        if !write(path, value) {
            println!("MISS {path}");
            failed += 1;
        }
    }
    failed
}

fn ensure_apn_backup(path: &str, query: impl FnOnce() -> Option<(i32, String)>) -> bool {
    match read_backup(path) {
        Ok(Some(existing)) => return backup_rows(&existing).is_some(),
        Ok(None) => {}
        Err(_) => return false,
    }
    let Some((0, output)) = query() else {
        return false;
    };
    if output.trim() == "No result found." {
        return write_backup(path, EMPTY_APN_BACKUP.trim_end());
    }
    if output
        .lines()
        .any(|line| !line.trim().is_empty() && !line.trim_start().starts_with("Row: "))
    {
        return false;
    }
    let rows: Vec<&str> = output.lines().filter(|l| l.contains("Row:")).collect();
    if rows.is_empty() {
        return false;
    }
    let body = rows.join("\n");
    backup_rows(&body).is_some() && write_backup(path, &body)
}

fn backup_rows(body: &str) -> Option<Vec<ApnRow>> {
    if body == EMPTY_APN_BACKUP.trim_end() {
        return Some(Vec::new());
    }
    let mut rows = Vec::new();
    for line in body.lines() {
        let row = parse_apn_row(line)?;
        if row.proto.is_none() || row.roam.is_none() || rows.iter().any(|r: &ApnRow| r.id == row.id)
        {
            return None;
        }
        rows.push(row);
    }
    if rows.is_empty() {
        None
    } else {
        Some(rows)
    }
}

fn restore_args(row: &ApnRow) -> Vec<String> {
    if !valid_id(&row.id)
        || [&row.proto, &row.roam]
            .iter()
            .any(|p| p.as_deref().is_some_and(|p| !valid_protocol(p)))
    {
        return Vec::new();
    }
    let mut args = vec![
        "update".into(),
        "--uri".into(),
        "content://telephony/carriers".into(),
    ];
    for (name, value) in [("protocol", &row.proto), ("roaming_protocol", &row.roam)] {
        if let Some(value) = value {
            let binding = if value == "NULL" {
                format!("{name}:n:")
            } else {
                format!("{name}:s:{value}")
            };
            args.extend(["--bind".into(), binding]);
        }
    }
    args
}

/// "Row: 12 _id=12, protocol=IPV4V6, roaming_protocol=IP" -> fields.
/// Missing columns stay absent; NULL and empty values must be restored too.
pub fn parse_apn_row(line: &str) -> Option<ApnRow> {
    let (index, _) = line.trim().strip_prefix("Row: ")?.split_once(' ')?;
    index.parse::<u32>().ok()?;
    let fields: Vec<(&str, &str)> = line
        .split(',')
        .filter_map(|field| {
            let (name, value) = field.trim().split_once('=')?;
            // The first projected field follows `Row: N `; subsequent ones do not.
            Some((name.split_whitespace().last()?, value.trim()))
        })
        .collect();
    let field = |name| fields.iter().find(|(k, _)| *k == name).map(|(_, v)| *v);
    let id = field("_id")?;
    if !valid_id(id)
        || ["_id", "protocol", "roaming_protocol"]
            .iter()
            .any(|key| fields.iter().filter(|(k, _)| k == key).count() > 1)
    {
        return None;
    }
    for name in ["protocol", "roaming_protocol"] {
        if field(name).is_some_and(|p| !valid_protocol(p)) {
            return None;
        }
    }
    Some(ApnRow {
        id: id.to_string(),
        proto: field("protocol").map(str::to_string),
        roam: field("roaming_protocol").map(str::to_string),
    })
}

fn valid_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 9 && id.bytes().all(|b| b.is_ascii_digit())
}

fn valid_protocol(value: &str) -> bool {
    matches!(value, "IP" | "IPV6" | "IPV4V6" | "PPP" | "NULL" | "")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn apn_update_uses_provider_supported_selection_and_verifies_readback() {
        for disable in [true, false] {
            let dir = crate::util::tests::scratch(if disable {
                "apn-provider-disable"
            } else {
                "apn-provider-restore"
            });
            let path = dir.join("backup");
            assert!(write_backup(
                path.to_str().unwrap(),
                "Row: 0 _id=12, protocol=IPV4V6, roaming_protocol=NULL"
            ));
            let mut proto = if disable { "IPV4V6" } else { "IP" }.to_string();
            let mut roam = "IP".to_string();
            let mut queried = false;
            let result = update_apns(path.to_str().unwrap(), disable, |_, args| {
                if args[0] == "update" {
                    // AOSP refuses a row URI together with a WHERE selection.
                    if args[2] != "content://telephony/carriers" {
                        return Some((0, String::new()));
                    }
                    let selection = args.windows(2).find(|p| p[0] == "--where").unwrap()[1];
                    assert_eq!(selection, "_id IN (12) AND type IS NOT NULL AND type NOT LIKE '%ims%' AND type NOT LIKE '%emergency%'");
                    proto = if disable { "IP" } else { "IPV4V6" }.into();
                    roam = if disable { "IP" } else { "NULL" }.into();
                    Some((0, String::new()))
                } else {
                    queried = true;
                    Some((
                        0,
                        format!("Row: 0 _id=12, protocol={proto}, roaming_protocol={roam}"),
                    ))
                }
            });
            assert_eq!(proto, if disable { "IP" } else { "IPV4V6" });
            assert_eq!(roam, if disable { "IP" } else { "NULL" });
            assert!(queried, "provider state must be checked after update");
            assert_eq!(result, Ok((0, 1)));
            fs::remove_dir_all(dir).unwrap();
        }
    }

    #[test]
    fn apn_exit_zero_without_updated_row_is_a_failure() {
        let dir = crate::util::tests::scratch("apn-provider-noop");
        let path = dir.join("backup");
        assert!(write_backup(
            path.to_str().unwrap(),
            "Row: 0 _id=12, protocol=IPV4V6, roaming_protocol=IP"
        ));
        for output in [
            "Row: 0 _id=12, protocol=IPV4V6, roaming_protocol=IP",
            "No result found.",
            "Error while accessing provider",
        ] {
            assert_eq!(
                update_apns(path.to_str().unwrap(), true, |_, args| {
                    Some((
                        0,
                        if args[0] == "query" {
                            output.into()
                        } else {
                            String::new()
                        },
                    ))
                }),
                Ok((1, 1))
            );
        }
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_full_carrier_table_needs_only_a_few_provider_calls() {
        // Each `content` call boots a runtime (about a second on a phone) and the
        // provider holds thousands of APNs: one call per row never finishes.
        let dir = crate::util::tests::scratch("apn-bulk");
        let path = dir.join("backup");
        let rows: Vec<String> = (1..=2000)
            .map(|i| format!("Row: {i} _id={i}, protocol=IPV4V6, roaming_protocol=IP"))
            .collect();
        assert!(write_backup(path.to_str().unwrap(), &rows.join("\n")));
        let mut calls = 0;
        let result = update_apns(path.to_str().unwrap(), true, |_, args| {
            calls += 1;
            if args[0] != "query" {
                return Some((0, String::new()));
            }
            let selection = args.windows(2).find(|p| p[0] == "--where").unwrap()[1];
            let ids = selection.split_once('(').unwrap().1.split_once(')').unwrap().0;
            let body = ids.split(',').map(|i| format!("Row: 0 _id={i}, protocol=IP, roaming_protocol=IP"));
            Some((0, body.collect::<Vec<_>>().join("\n")))
        });
        assert_eq!(result, Ok((0, 2000)));
        assert!(calls <= 10, "{calls} provider calls");
        fs::remove_dir_all(dir).unwrap();
    }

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
        assert_eq!(row.proto.as_deref(), Some("NULL"));
        assert_eq!(row.roam.as_deref(), Some("IPV6"));
        // no comma: value runs to end of line
        let row2 = parse_apn_row("Row: 8 _id=8, protocol=IP").unwrap();
        assert_eq!(row2.roam, None);
        assert_eq!(row2.proto.as_deref(), Some("IP"));
    }

    #[test]
    fn non_row_lines_rejected() {
        assert!(parse_apn_row("garbage").is_none());
    }

    #[test]
    fn apn_fields_can_arrive_in_any_projection_order() {
        let row = parse_apn_row("Row: 0 roaming_protocol=IP, _id=12, protocol=IPV4V6").unwrap();
        assert_eq!(row.proto.as_deref(), Some("IPV4V6"));
        assert_eq!(row.roam.as_deref(), Some("IP"));
    }

    #[test]
    fn apn_row_rejects_invalid_ids() {
        assert!(parse_apn_row("Row: 0 _id=../12, protocol=IP").is_none());
    }

    #[test]
    fn apn_restore_supplies_distinct_content_arguments() {
        let row = parse_apn_row("Row: 12 _id=12, protocol=IPV4V6, roaming_protocol=IP").unwrap();
        assert_eq!(
            restore_args(&row),
            vec![
                "update",
                "--uri",
                "content://telephony/carriers",
                "--bind",
                "protocol:s:IPV4V6",
                "--bind",
                "roaming_protocol:s:IP"
            ]
        );
    }

    #[test]
    fn apn_backup_failure_must_abort_the_update() {
        let path =
            std::env::temp_dir().join(format!("pingtweak-no-dir-{}/backup", std::process::id()));
        assert!(!ensure_apn_backup(path.to_str().unwrap(), || Some((
            0,
            "Row: 0 _id=1, protocol=IPV4V6, roaming_protocol=IP".into()
        ))));
    }

    #[test]
    fn apn_query_failure_cannot_be_used_as_a_backup() {
        let path =
            std::env::temp_dir().join(format!("pingtweak-query-failure-{}", std::process::id()));
        let result = ensure_apn_backup(path.to_str().unwrap(), || {
            Some((1, "provider unavailable".into()))
        });
        let _ = fs::remove_file(path);
        assert!(!result);
    }

    #[test]
    fn apn_backup_rejects_missing_original_columns() {
        for row in [
            "Row: 0 _id=1, protocol=IP",
            "Row: 0 _id=1, roaming_protocol=IP",
        ] {
            let path = std::env::temp_dir()
                .join(format!("pingtweak-incomplete-apn-{}", std::process::id()));
            let _ = fs::remove_file(&path);
            let result = ensure_apn_backup(path.to_str().unwrap(), || Some((0, row.into())));
            let _ = fs::remove_file(&path);
            assert!(!result, "incomplete row was accepted: {row}");
        }
    }

    #[test]
    fn ipv6_failed_sysctl_writes_are_counted() {
        assert_eq!(write_ipv6_state(true, |_, _| false), 3);
    }

    #[test]
    fn apn_restore_refuses_forged_protocols_and_row_ids() {
        for row in [
            "Row: 1 _id=../../x, protocol=IP",
            "Row: 1 _id=1/../2, protocol=IP",
            "Row: 1 _id=1, protocol=IP;reboot",
            "Row: 1 _id=1, protocol=evil, roaming_protocol=also",
            "Row: 1 _id=, protocol=IP",
            "Row: 1 _id=12345678901, protocol=IP",
            "Row: 1 _id=9999999999999999999999, protocol=IP",
        ] {
            assert!(parse_apn_row(row).is_none(), "{row}");
        }
    }

    #[test]
    fn apn_updates_preserve_null_and_empty_values_and_count_failures() {
        let dir = crate::util::tests::scratch("apn-update");
        let path = dir.join("backup");
        assert!(ensure_apn_backup(path.to_str().unwrap(), || {
            Some((0, "Row: 0 _id=1, protocol=NULL, roaming_protocol=\nRow: 1 _id=2, protocol=IPV4V6, roaming_protocol=IP".into()))
        }));
        let mut calls = Vec::new();
        assert_eq!(
            update_apns(path.to_str().unwrap(), false, |cmd, args| {
                assert_eq!(cmd, "content");
                calls.push(args.iter().map(|s| s.to_string()).collect::<Vec<_>>());
                if args[0] == "query" {
                    Some((0, "Row: 0 _id=1, protocol=NULL, roaming_protocol=".into()))
                } else {
                    Some((if calls.len() == 1 { 0 } else { 1 }, String::new()))
                }
            }),
            Ok((1, 2))
        );
        assert_eq!(
            &calls[0][..7],
            [
                "update",
                "--uri",
                "content://telephony/carriers",
                "--bind",
                "protocol:n:",
                "--bind",
                "roaming_protocol:s:"
            ]
        );
        assert_eq!(
            &calls[0][7..],
            ["--where", &format!("_id IN (1) AND {DATA_APNS}")]
        );
        let mut updates = Vec::new();
        assert_eq!(
            update_apns(path.to_str().unwrap(), true, |_, args| {
                if args[0] == "query" {
                    Some((0, "Row: 0 _id=1, protocol=IP, roaming_protocol=IP\nRow: 1 _id=2, protocol=IP, roaming_protocol=IP".into()))
                } else {
                    updates.push(args.last().unwrap().to_string());
                    Some((0, String::new()))
                }
            }),
            Ok((0, 2))
        );
        assert_eq!(updates, [format!("_id IN (1,2) AND {DATA_APNS}")]);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn apn_restore_rejects_invalid_existing_backup_before_provider_calls() {
        let dir = crate::util::tests::scratch("apn-invalid");
        let path = dir.join("backup");
        assert_eq!(
            update_apns(path.to_str().unwrap(), false, |_, _| panic!(
                "absent backup"
            )),
            Ok((0, 0))
        );
        assert!(write_backup(
            path.to_str().unwrap(),
            "Row: 0 _id=1, protocol=IP"
        ));
        assert_eq!(
            update_apns(path.to_str().unwrap(), false, |_, _| panic!(
                "invalid backup"
            )),
            Err(())
        );
        assert!(!ensure_apn_backup(path.to_str().unwrap(), || panic!(
            "must not replace invalid original"
        )));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn empty_carrier_query_is_saved_as_a_valid_no_apn_snapshot() {
        let dir = crate::util::tests::scratch("apn-empty");
        let path = dir.join("backup");
        assert!(ensure_apn_backup(path.to_str().unwrap(), || Some((
            0,
            "No result found.".into()
        ))));
        assert_eq!(fs::read_to_string(&path).unwrap(), "PINGPIMP_APN_BACKUP_V1");
        let mut called = false;
        assert_eq!(
            update_apns(path.to_str().unwrap(), true, |_, _| {
                called = true;
                Some((0, String::new()))
            }),
            Ok((0, 0))
        );
        assert!(!called);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn airplane_restore_failure_is_reported() {
        let mut calls = Vec::new();
        assert_eq!(
            reattach(
                |_, args| {
                    calls.push(args[2].to_string());
                    Some((if args[2] == "enable" { 0 } else { 1 }, String::new()))
                },
                || {}
            ),
            (1, 1)
        );
        assert_eq!(calls, ["enable", "disable"]);
    }

    #[test]
    fn null_apn_protocol_is_restored_as_null() {
        let row = parse_apn_row("Row: 0 _id=1, protocol=NULL, roaming_protocol=IP").unwrap();
        assert_eq!(
            restore_args(&row),
            vec![
                "update",
                "--uri",
                "content://telephony/carriers",
                "--bind",
                "protocol:n:",
                "--bind",
                "roaming_protocol:s:IP"
            ]
        );
    }

    #[test]
    fn disabling_ipv6_preserves_loopback_after_the_all_write() {
        let mut loopback = "0".to_string();
        write_ipv6_state(true, |path, value| {
            // Linux's conf/all/disable_ipv6 handler also updates each iface.
            if path.ends_with("/all/disable_ipv6") || path.ends_with("/lo/disable_ipv6") {
                loopback = value.to_string();
            }
            true
        });
        assert_eq!(loopback, "0");
    }
}
