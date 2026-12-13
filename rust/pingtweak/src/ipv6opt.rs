//! ipv6opt: the "IPv6 Optimize" toggle, natively. The sysctl table is the
//! user's ipv6.sh, implemented in Rust instead of a shell script:
//!
//!   1. IPv6 stays on globally and for new interfaces
//!      (net.ipv6.conf.{all,default}.disable_ipv6 = 0);
//!   2. the Neighbor Discovery Protocol cache limits are raised
//!      (gc_thresh 512/1024/2048) so resolved neighbors survive instead of
//!      being re-resolved through the (slow) NDP dance every few minutes;
//!   3. three router solicitations are sent on attach
//!      (conf.{all,default}.router_solicitations = 3) so a fresh address
//!      arrives quickly after a network change.
//!
//! Reversible by construction: the device's own values of every key are
//! backed up once into /data/local/tmp/pingpimp_ipv6opt_backup (same pattern
//! as the APN backup in ipv6.rs), and "off" restores exactly those values -
//! the tweak never invents kernel defaults. The backup is dropped after a
//! clean restore, so the next "on" snapshots fresh values again.
//!
//! Interaction with "Disable IPv6": the Kotlin layer never calls this while
//! the disable toggle is on (and restores this tweak first when the user
//! enables the disable), so the two never fight over disable_ipv6.

use crate::util::{path_exists, read_backup, read_trim, write_backup, write_sys};
use std::fs;

const BACKUP: &str = "/data/local/tmp/pingpimp_ipv6opt_backup";

/// (path, value) pairs exactly as ipv6.sh writes them, in script order.
pub const TABLE: &[(&str, &str)] = &[
    // 1. Keep IPv6 active globally and for future interfaces.
    ("/proc/sys/net/ipv6/conf/all/disable_ipv6", "0"),
    ("/proc/sys/net/ipv6/conf/default/disable_ipv6", "0"),
    // 2. Neighbor Discovery Protocol cache: more entries before GC kicks in.
    ("/proc/sys/net/ipv6/neigh/default/gc_thresh1", "512"),
    ("/proc/sys/net/ipv6/neigh/default/gc_thresh2", "1024"),
    ("/proc/sys/net/ipv6/neigh/default/gc_thresh3", "2048"),
    // 3. Router Solicitation: re-attach gets an address fast.
    ("/proc/sys/net/ipv6/conf/all/router_solicitations", "3"),
    ("/proc/sys/net/ipv6/conf/default/router_solicitations", "3"),
];

/// `ipv6opt <on|off>`: apply the table, or restore the backed-up originals.
/// Output contract: `RESULT <failed> <total>` plus `MISS <path>` lines, the
/// same shape nic.sh/irq.sh taught the Kotlin log to read. `UNSUPPORTED` when
/// the kernel has no IPv6 at all; `NOBACKUP` when off has nothing to restore.
pub fn cmd_ipv6opt(args: &[&str]) -> i32 {
    let mode = args.first().copied().unwrap_or("on");
    if !path_exists("/proc/sys/net/ipv6") {
        println!("UNSUPPORTED");
        return 0;
    }
    if mode == "off" {
        restore()
    } else {
        optimize()
    }
}

fn optimize() -> i32 {
    optimize_at(BACKUP, read_trim, write_sys)
}

fn optimize_at(
    backup: &str,
    read: impl Fn(&str) -> Option<String>,
    write: impl Fn(&str, &str) -> bool,
) -> i32 {
    // Snapshot the device's own values once, before the first rewrite.
    // Keys this ROM does not export are simply absent from the backup and
    // are then never touched by restore either.
    let body = match read_backup(backup) {
        Ok(Some(body)) => body,
        Ok(None) => {
            let mut body = String::new();
            for (path, _) in TABLE {
                if let Some(v) = read(path) {
                    body.push_str(path);
                    body.push('=');
                    body.push_str(&v);
                    body.push('\n');
                }
            }
            if parse_backup(&body).is_empty() || !write_backup(backup, &body) {
                println!("BACKUP_FAILED\nRESULT 1 1");
                return 1;
            }
            body
        }
        Err(_) => {
            println!("BACKUP_FAILED\nRESULT 1 1");
            return 1;
        }
    };
    let originals = parse_backup(&body);
    if originals.is_empty() {
        println!("BACKUP_FAILED\nRESULT 1 1");
        return 1;
    }
    let mut failed = 0;
    for (path, value) in TABLE
        .iter()
        .filter(|(path, _)| originals.iter().any(|(saved, _)| saved == path))
    {
        if !write(path, value) {
            println!("MISS {path}");
            failed += 1;
        }
    }
    println!("RESULT {failed} {}", originals.len());
    exit_of(failed)
}

fn restore() -> i32 {
    restore_at(BACKUP, write_sys)
}

fn restore_at(backup: &str, mut write: impl FnMut(&str, &str) -> bool) -> i32 {
    let body = match read_backup(backup) {
        Ok(Some(body)) => body,
        Ok(None) => {
            println!("NOBACKUP");
            return 0;
        }
        Err(_) => {
            println!("BACKUP_FAILED\nRESULT 1 1");
            return 1;
        }
    };
    let pairs = parse_backup(&body);
    if pairs.is_empty() {
        println!("BACKUP_FAILED\nRESULT 1 1");
        return 1;
    }
    let mut failed = 0;
    for (path, value) in &pairs {
        if !write(path, value) {
            println!("MISS {path}");
            failed += 1;
        }
    }
    // Drop the backup only after a clean restore: a half-applied restore
    // stays re-restorable on the next call.
    if failed == 0 {
        if fs::remove_file(backup).is_err() {
            println!("BACKUP_FAILED");
            failed += 1;
        }
    }
    println!("RESULT {failed} {}", pairs.len());
    exit_of(failed)
}

fn exit_of(failed: i32) -> i32 {
    if failed > 0 {
        1
    } else {
        0
    }
}

/// Only known "path=numeric-value" rows; reject corrupt backups as a whole.
pub fn parse_backup(text: &str) -> Vec<(String, String)> {
    let mut pairs = Vec::new();
    for line in text.lines().map(str::trim).filter(|l| !l.is_empty()) {
        let Some((path, value)) = line.split_once('=') else {
            return Vec::new();
        };
        // This root-readable backup lives outside app-private storage. It
        // must never become a general-purpose file overwrite instruction.
        let digits = value.strip_prefix('-').unwrap_or(value);
        let numeric = value.parse::<i32>().ok();
        let valid_value = numeric.is_some_and(|n| {
            if path.ends_with("/router_solicitations") {
                n >= -1
            } else if path.ends_with("/disable_ipv6") {
                (0..=1).contains(&n)
            } else {
                n >= 0
            }
        });
        if !TABLE.iter().any(|(p, _)| *p == path)
            || digits.is_empty()
            || digits.len() > 10
            || !digits.bytes().all(|b| b.is_ascii_digit())
            || !valid_value
            || pairs.iter().any(|(saved, _)| saved == path)
        {
            return Vec::new();
        }
        pairs.push((path.to_string(), value.to_string()));
    }
    pairs
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn optimize_preserves_unlimited_router_solicitations() {
        let dir = crate::util::tests::scratch("opt-unlimited");
        let path = dir.join("backup");
        let key = "/proc/sys/net/ipv6/conf/default/router_solicitations";
        let writes = std::cell::RefCell::new(Vec::new());
        assert_eq!(
            optimize_at(
                path.to_str().unwrap(),
                |p| { (p == key).then(|| "-1".into()) },
                |p, v| {
                    writes.borrow_mut().push((p.to_string(), v.to_string()));
                    true
                }
            ),
            0
        );
        assert_eq!(*writes.borrow(), vec![(key.to_string(), "3".into())]);
        assert_eq!(fs::read_to_string(&path).unwrap(), format!("{key}=-1\n"));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn restore_accepts_existing_unlimited_router_snapshot() {
        let dir = crate::util::tests::scratch("opt-unlimited-restore");
        let path = dir.join("backup");
        let key = "/proc/sys/net/ipv6/conf/all/router_solicitations";
        assert!(write_backup(path.to_str().unwrap(), &format!("{key}=-1\n")));
        let mut restored = Vec::new();
        assert_eq!(
            restore_at(path.to_str().unwrap(), |p, v| {
                restored.push((p.to_string(), v.to_string()));
                true
            }),
            0
        );
        assert_eq!(restored, vec![(key.to_string(), "-1".into())]);
        assert!(!path.exists());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn backup_rejects_out_of_range_values_for_each_kernel_key() {
        for (path, value) in [
            ("/proc/sys/net/ipv6/conf/default/router_solicitations", "-2"),
            (
                "/proc/sys/net/ipv6/conf/default/router_solicitations",
                "2147483648",
            ),
            ("/proc/sys/net/ipv6/conf/all/disable_ipv6", "-1"),
            ("/proc/sys/net/ipv6/conf/all/disable_ipv6", "2"),
            ("/proc/sys/net/ipv6/neigh/default/gc_thresh1", "-1"),
        ] {
            assert!(parse_backup(&format!("{path}={value}")).is_empty());
        }
    }

    #[test]
    fn table_is_the_script() {
        // The exact seven writes of ipv6.sh, nothing more.
        assert_eq!(TABLE.len(), 7);
        assert_eq!(TABLE[0], ("/proc/sys/net/ipv6/conf/all/disable_ipv6", "0"));
        assert_eq!(
            TABLE[1],
            ("/proc/sys/net/ipv6/conf/default/disable_ipv6", "0")
        );
        assert_eq!(
            TABLE[2],
            ("/proc/sys/net/ipv6/neigh/default/gc_thresh1", "512")
        );
        assert_eq!(
            TABLE[3],
            ("/proc/sys/net/ipv6/neigh/default/gc_thresh2", "1024")
        );
        assert_eq!(
            TABLE[4],
            ("/proc/sys/net/ipv6/neigh/default/gc_thresh3", "2048")
        );
        assert_eq!(
            TABLE[5],
            ("/proc/sys/net/ipv6/conf/all/router_solicitations", "3")
        );
        assert_eq!(
            TABLE[6],
            ("/proc/sys/net/ipv6/conf/default/router_solicitations", "3")
        );
    }

    #[test]
    fn backup_parse() {
        let pairs = parse_backup(
            "/proc/sys/net/ipv6/conf/all/disable_ipv6=0\n/proc/sys/net/ipv6/neigh/default/gc_thresh1=128\n",
        );
        assert_eq!(pairs.len(), 2);
        assert_eq!(pairs[0].1, "0");
        assert_eq!(pairs[1].0, "/proc/sys/net/ipv6/neigh/default/gc_thresh1");
        assert_eq!(pairs[1].1, "128");
    }

    #[test]
    fn backup_parse_ignores_junk() {
        assert!(parse_backup("").is_empty());
        assert!(parse_backup("\n   \n").is_empty());
        // no '=' separator, empty path, stray line: all skipped
        assert!(parse_backup("garbage\n").is_empty());
        assert!(parse_backup("=value\n").is_empty());
    }

    #[test]
    fn exit_code_shape() {
        assert_eq!(exit_of(0), 0);
        assert_eq!(exit_of(3), 1);
    }

    #[test]
    fn restore_rejects_unrelated_paths_and_invalid_values() {
        assert!(parse_backup("/data/local/tmp/other=1\n").is_empty());
        assert!(parse_backup("/proc/sys/net/ipv6/conf/all/disable_ipv6=0\n1\n").is_empty());
        assert!(parse_backup("/proc/sys/net/ipv6/conf/all/disable_ipv6=abc\n").is_empty());
    }

    #[test]
    fn optimize_does_not_write_kernel_values_without_a_durable_backup() {
        let missing = std::env::temp_dir().join(format!(
            "pingtweak-missing-backup-{}/backup",
            std::process::id()
        ));
        let writes = std::cell::Cell::new(0);
        let result = optimize_at(
            missing.to_str().unwrap(),
            |_| Some("0".into()),
            |_, _| {
                writes.set(writes.get() + 1);
                true
            },
        );
        assert_eq!(writes.get(), 0);
        assert_eq!(result, 1);
    }

    #[test]
    fn optimize_rejects_duplicate_original_keys() {
        assert!(parse_backup("/proc/sys/net/ipv6/conf/all/disable_ipv6=0\n/proc/sys/net/ipv6/conf/all/disable_ipv6=1\n").is_empty());
    }

    #[test]
    fn optimize_changes_only_keys_with_saved_originals_and_preserves_snapshot() {
        let dir = crate::util::tests::scratch("opt-partial");
        let path = dir.join("backup");
        let body = "/proc/sys/net/ipv6/conf/all/router_solicitations=1\n";
        assert!(write_backup(path.to_str().unwrap(), body));
        let writes = std::cell::RefCell::new(Vec::new());
        assert_eq!(
            optimize_at(
                path.to_str().unwrap(),
                |_| panic!("must not replace existing originals"),
                |p, v| {
                    writes.borrow_mut().push((p.to_string(), v.to_string()));
                    true
                }
            ),
            0
        );
        assert_eq!(
            *writes.borrow(),
            vec![(
                "/proc/sys/net/ipv6/conf/all/router_solicitations".into(),
                "3".into()
            )]
        );
        assert_eq!(fs::read_to_string(&path).unwrap(), body);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn invalid_existing_backup_is_a_failure_on_apply_and_restore() {
        let dir = crate::util::tests::scratch("opt-corrupt");
        let path = dir.join("backup");
        assert!(write_backup(path.to_str().unwrap(), "corrupt"));
        assert_eq!(
            optimize_at(
                path.to_str().unwrap(),
                |_| panic!("invalid is not absent"),
                |_, _| panic!("no writes without originals")
            ),
            1
        );
        assert_eq!(
            restore_at(path.to_str().unwrap(), |_, _| panic!(
                "no writes from invalid backup"
            )),
            1
        );
        assert_eq!(fs::read_to_string(&path).unwrap(), "corrupt");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn failed_restore_keeps_backup_for_retry() {
        let dir = crate::util::tests::scratch("opt-retry");
        let path = dir.join("backup");
        assert!(write_backup(
            path.to_str().unwrap(),
            "/proc/sys/net/ipv6/conf/all/router_solicitations=1\n"
        ));
        assert_eq!(restore_at(path.to_str().unwrap(), |_, _| false), 1);
        assert!(path.exists());
        let mut restored = Vec::new();
        assert_eq!(
            restore_at(path.to_str().unwrap(), |p, v| {
                restored.push((p.to_string(), v.to_string()));
                true
            }),
            0
        );
        assert_eq!(
            restored,
            vec![(
                "/proc/sys/net/ipv6/conf/all/router_solicitations".into(),
                "1".into()
            )]
        );
        assert!(!path.exists());
        fs::remove_dir_all(dir).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn optimize_refuses_symlink_backup_without_kernel_writes() {
        let dir =
            std::env::temp_dir().join(format!("pingtweak-opt-symlink-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let target = dir.join("target");
        let backup = dir.join("backup");
        fs::write(&target, "/proc/sys/net/ipv6/conf/all/disable_ipv6=1\n").unwrap();
        std::os::unix::fs::symlink(&target, &backup).unwrap();
        let writes = std::cell::Cell::new(0);
        let result = optimize_at(
            backup.to_str().unwrap(),
            |_| Some("0".into()),
            |_, _| {
                writes.set(writes.get() + 1);
                true
            },
        );
        fs::remove_dir_all(&dir).unwrap();
        assert_eq!(writes.get(), 0);
        assert_eq!(result, 1);
    }
}
