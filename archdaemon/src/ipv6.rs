//! ipv6.sh, natively. Reversible by construction:
//!  - the protocol of every APN row we rewrite is backed up once
//!    (/data/adb/pingpimp/apn_backup), and "on" restores those values
//!    instead of blindly forcing IPV4V6 everywhere;
//!  - IMS and emergency APNs are never rewritten, so VoLTE and emergency
//!    registration survive on any carrier;
//!  - an IPv6-only carrier refuses the change (forcing IPv4 there would
//!    switch mobile data off completely);
//!  - lo keeps ::1 (loopback IPv6 stays functional);
//!  - defer live changes while tethering and recheck the hotspot before reattaching.

use crate::tweaks::iw_interfaces;
use crate::util::{read_backup, run_capture, run_quiet, write_backup, write_sys};
#[cfg(test)]
use std::fs;

const BACKUP: &str = "/data/adb/pingpimp/apn_backup";
const DATA_APNS: &str =
    "type IS NOT NULL AND type NOT LIKE '%ims%' AND type NOT LIKE '%emergency%'";
const EMPTY_APN_BACKUP: &str = "PINGPIMP_APN_BACKUP_V1\n";

pub fn cmd_ipv6(args: &[&str]) -> i32 {
    ipv6_with_probe(args, iw_interfaces().as_ref())
}

pub(crate) fn ipv6_with_probe(args: &[&str], probe: Option<&crate::tweaks::IwIfaces>) -> i32 {
    let mode = args.first().copied().unwrap_or("off");
    let scope = args.get(1).copied().unwrap_or("live");
    let disable = mode != "on";

    let Some(iw) = probe else {
        println!("APUNKNOWN");
        return 1;
    };
    if !iw.aps.is_empty() {
        println!("APACTIVE");
        return 1;
    }

    // --- IPv6-only carrier guard (both paths) ----------------------------
    if disable && carrier_is_v6_only() {
        println!("IPV6ONLY");
        return 0;
    }

    let live = scope != "boot";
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
    if confirmed_no_ap(iw) && failed == 0 {
        if args.get(2) == Some(&"--defer-reattach") {
            println!("REATTACH");
        } else {
            let (missed, cycles) = reattach_live();
            failed += missed;
            total += cycles;
        }
    }
    println!("RESULT {failed} {total}");
    i32::from(failed > 0)
}

fn confirmed_no_ap(iw: &crate::tweaks::IwIfaces) -> bool {
    iw.has_iw
        && iw.aps.is_empty()
        && !iw.pairs.is_empty()
        && iw.pairs.iter().all(|(_, kind)| {
            matches!(
                kind.as_str(),
                "managed" | "P2P-client" | "P2P-device" | "monitor" | "IBSS" | "mesh point"
            )
        })
}

pub(crate) fn reattach_live() -> (usize, usize) {
    reattach(
        0,
        iw_interfaces().as_ref(),
        |mode| {
            crate::util::run_bounded(
                std::path::Path::new("/system/bin/cmd"),
                &["connectivity", "airplane-mode", mode],
                3,
            )
            .0
        },
        std::thread::sleep,
    )
}

pub(crate) fn reattach(
    failed: usize,
    probe: Option<&crate::tweaks::IwIfaces>,
    mut switch: impl FnMut(&'static str) -> i32,
    pause: impl FnOnce(std::time::Duration),
) -> (usize, usize) {
    if failed != 0 || !probe.is_some_and(confirmed_no_ap) {
        return (0, 0);
    }
    let enabled = switch("enable");
    if enabled != 0 && enabled != 124 {
        println!("CYCLE_SKIPPED");
        return (0, 0);
    }
    // A timed-out command may already have changed the radio state.
    if enabled == 0 {
        pause(std::time::Duration::from_secs(1));
    }
    if switch("disable") != 0 {
        println!("MISS AIRPLANE_RESTORE");
        return (1, 1);
    }
    (0, usize::from(enabled == 0))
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
    let mut groups = std::collections::BTreeMap::new();
    for row in &rows {
        let target = if disable {
            ("IP", "IP")
        } else {
            (row.proto.as_deref().ok_or(())?, row.roam.as_deref().ok_or(())?)
        };
        groups.entry(target).or_insert_with(Vec::new).push(row.id.as_str());
    }
    let mut failed = 0;
    for ((proto, roam), ids) in groups {
        for batch in ids.chunks(500) {
            let filter = if batch.len() == 1 {
                format!("_id={}", batch[0])
            } else {
                format!("_id IN ({})", batch.join(","))
            };
            let selection = format!("{filter} AND {DATA_APNS}");
            let mut args = protocol_args(proto, roam);
            args.extend(["--where".into(), selection.clone()]);
            let argv: Vec<&str> = args.iter().map(String::as_str).collect();
            if !matches!(run("content", &argv), Some((0, _))) {
                failed += batch.len();
                continue;
            }
            let current = match run(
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
                Some((0, body)) => backup_rows(&body),
                _ => None,
            };
            let verified: std::collections::BTreeSet<_> = current.unwrap_or_default().into_iter()
                .filter(|row| row.proto.as_deref() == Some(proto) && row.roam.as_deref() == Some(roam))
                .map(|row| row.id).collect();
            failed += batch.iter().filter(|id| !verified.contains(**id)).count();
        }
    }
    if failed > 0 {
        println!("MISS APN {failed}");
    }
    Ok((failed, rows.len()))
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

pub(crate) fn valid_backup(body: &str) -> bool {
    backup_rows(body).is_some()
}

fn backup_rows(body: &str) -> Option<Vec<ApnRow>> {
    if body == EMPTY_APN_BACKUP.trim_end() {
        return Some(Vec::new());
    }
    let mut rows = Vec::new();
    let mut ids = std::collections::BTreeSet::new();
    for line in body.lines() {
        let row = parse_apn_row(line)?;
        if row.proto.is_none() || row.roam.is_none() || !ids.insert(row.id.clone())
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

fn protocol_args(proto: &str, roam: &str) -> Vec<String> {
    let mut args = vec![
        "update".into(),
        "--uri".into(),
        "content://telephony/carriers".into(),
    ];
    for (name, value) in [("protocol", proto), ("roaming_protocol", roam)] {
            let binding = if value == "NULL" {
                format!("{name}:n:")
            } else {
                format!("{name}:s:{value}")
            };
            args.extend(["--bind".into(), binding]);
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
    fn large_apn_backup_roundtrips_in_bounded_batches() {
        use std::collections::BTreeMap;
        let dir = crate::util::tests::scratch("large-apn");
        let path = dir.join("backup");
        let mut db = BTreeMap::new();
        let mut backup = String::new();
        for i in 1..=4901 {
            let id = i * 3;
            let (p, r) = match i % 3 {
                0 => ("IPV4V6", "IP"),
                1 => ("NULL", ""),
                _ => ("IP", "IPV4V6"),
            };
            db.insert(id, (p.to_owned(), r.to_owned()));
            backup.push_str(&format!("Row: {i} _id={id}, protocol={p}, roaming_protocol={r}\n"));
        }
        let originals = db.clone();
        assert!(write_backup(path.to_str().unwrap(), &backup));
        for disable in [true, false] {
            let mut calls = 0;
            let mut checked = std::collections::BTreeSet::new();
            let result = update_apns(path.to_str().unwrap(), disable, |_, args| {
                calls += 1;
                assert!(calls <= 32, "too many provider processes for the 90s worker");
                assert_eq!(args[2], "content://telephony/carriers");
                let where_clause = args.windows(2).find(|a| a[0] == "--where").unwrap()[1];
                let filter = where_clause.strip_suffix(&format!(" AND {DATA_APNS}")).unwrap();
                let ids = filter.strip_prefix("_id=").or_else(|| filter.strip_prefix("_id IN (")?.strip_suffix(')')).unwrap();
                let mut output = String::new();
                for (index, id) in ids.split(',').rev().enumerate() {
                    assert!(index < 500);
                    let id = id.parse::<usize>().unwrap();
                    let row = db.get_mut(&id).unwrap();
                    if args[0] == "update" {
                        let value = |s: &str| if s.ends_with(":n:") { "NULL".to_owned() } else { s.split_once(":s:").unwrap().1.to_owned() };
                        *row = (value(args[4]), value(args[6]));
                    } else {
                        assert!(checked.insert(id));
                        output.push_str(&format!("Row: {index} _id={id}, protocol={}, roaming_protocol={}\n", row.0, row.1));
                    }
                }
                Some((0, output))
            });
            assert_eq!(result, Ok((0, 4901)));
            assert_eq!(checked.len(), 4901);
            if disable {
                assert!(db.values().all(|(p, r)| p == "IP" && r == "IP"));
            } else {
                assert_eq!(db, originals);
            }
        }
        fs::remove_dir_all(dir).unwrap();
    }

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
                    assert_eq!(selection, "_id=12 AND type IS NOT NULL AND type NOT LIKE '%ims%' AND type NOT LIKE '%emergency%'");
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
            protocol_args(row.proto.as_deref().unwrap(), row.roam.as_deref().unwrap()),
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
                    Some((if args.last().unwrap().starts_with("_id=1 ") { 0 } else { 1 }, String::new()))
                }
            }),
            Ok((1, 2))
        );
        let first = calls.iter().find(|a| a[0] == "update" && a.last().unwrap().starts_with("_id=1 ")).unwrap();
        assert_eq!(
            &first[..7],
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
            &first[7..],
            ["--where", &format!("_id=1 AND {DATA_APNS}")]
        );
        assert_eq!(
            update_apns(path.to_str().unwrap(), true, |_, args| {
                let selection = args.windows(2).find(|p| p[0] == "--where").unwrap()[1];
                assert_eq!(selection, format!("_id IN (1,2) AND {DATA_APNS}"));
                if args[0] == "query" {
                    Some((0, "Row: 0 _id=1, protocol=IP, roaming_protocol=IP".into()))
                } else {
                    Some((0, String::new()))
                }
            }),
            Ok((1, 2))
        );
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
    fn ipv6_known_no_ap_reattaches_after_success() {
        let iw =
            crate::tweaks::probe_iw(Some((0, "Interface wlan0\n type managed".into())), vec![]);
        let calls = std::cell::RefCell::new(Vec::new());
        assert_eq!(
            reattach(
                0,
                iw.as_ref(),
                |mode| {
                    calls.borrow_mut().push(mode);
                    0
                },
                |duration| {
                    assert_eq!(duration, std::time::Duration::from_secs(1));
                    calls.borrow_mut().push("pause");
                }
            ),
            (0, 1)
        );
        assert_eq!(calls.into_inner(), ["enable", "pause", "disable"]);
        assert_eq!(reattach(1, iw.as_ref(), |_| panic!(), |_| panic!()), (0, 0));
    }

    #[test]
    fn ipv6_active_or_unknown_ap_never_cycles() {
        for iw in [
            crate::tweaks::probe_iw(Some((0, "Interface wlan0\n type AP".into())), vec![]),
            crate::tweaks::probe_iw(None, vec!["wlan0".into()]),
            crate::tweaks::probe_iw(Some((1, String::new())), vec![]),
        ] {
            assert_eq!(reattach(0, iw.as_ref(), |_| panic!(), |_| panic!()), (0, 0));
        }
    }

    #[test]
    fn incomplete_iw_success_never_authorizes_reattach() {
        for text in [
            "",
            "Interface ap0",
            "Interface ap0\nInterface wlan0\n type managed",
            "Interface wlan0\n type managed\nInterface ap0\n type",
            "Interface wlan0\n type unknown",
        ] {
            let iw = crate::tweaks::probe_iw(Some((0, text.into())), vec![]);
            assert_eq!(
                reattach(0, iw.as_ref(), |_| panic!("{text:?}"), |_| panic!()),
                (0, 0)
            );
        }
    }

    #[test]
    fn timed_out_enable_still_attempts_disable() {
        let iw =
            crate::tweaks::probe_iw(Some((0, "Interface wlan0\n type managed".into())), vec![]);
        let mut calls = vec![];
        let result = reattach(
            0,
            iw.as_ref(),
            |mode| {
                calls.push(mode);
                if mode == "enable" {
                    124
                } else {
                    0
                }
            },
            |_| panic!(),
        );
        assert_eq!(calls, ["enable", "disable"]);
        assert_eq!(result, (0, 0));
    }

    #[test]
    fn airplane_restore_failure_is_reported() {
        let iw =
            crate::tweaks::probe_iw(Some((0, "Interface wlan0\n type managed".into())), vec![]);
        assert_eq!(
            reattach(0, iw.as_ref(), |mode| i32::from(mode != "enable"), |_| {}),
            (1, 1)
        );
    }

    #[test]
    fn null_apn_protocol_is_restored_as_null() {
        let row = parse_apn_row("Row: 0 _id=1, protocol=NULL, roaming_protocol=IP").unwrap();
        assert_eq!(
            protocol_args(row.proto.as_deref().unwrap(), row.roam.as_deref().unwrap()),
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
