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

use crate::util::{path_exists, read_trim, write_sys};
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
    // Snapshot the device's own values once, before the first rewrite.
    // Keys this ROM does not export are simply absent from the backup and
    // are then never touched by restore either.
    if read_trim(BACKUP).unwrap_or_default().is_empty() {
        let mut body = String::new();
        for (path, _) in TABLE {
            if let Some(v) = read_trim(path) {
                body.push_str(path);
                body.push('=');
                body.push_str(&v);
                body.push('\n');
            }
        }
        let _ = fs::write(BACKUP, body);
    }
    let mut failed = 0;
    for (path, value) in TABLE {
        if !write_sys(path, value) {
            println!("MISS {path}");
            failed += 1;
        }
    }
    println!("RESULT {failed} {}", TABLE.len());
    exit_of(failed)
}

fn restore() -> i32 {
    let body = fs::read_to_string(BACKUP).unwrap_or_default();
    let pairs = parse_backup(&body);
    if pairs.is_empty() {
        println!("NOBACKUP");
        return 0;
    }
    let mut failed = 0;
    for (path, value) in &pairs {
        if !write_sys(path, value) {
            println!("MISS {path}");
            failed += 1;
        }
    }
    // Drop the backup only after a clean restore: a half-applied restore
    // stays re-restorable on the next call.
    if failed == 0 {
        let _ = fs::remove_file(BACKUP);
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

/// "path=value" lines; malformed lines are skipped. Pure, so it can be tested.
pub fn parse_backup(text: &str) -> Vec<(String, String)> {
    text.lines()
        .filter_map(|line| {
            let line = line.trim();
            if line.is_empty() {
                return None;
            }
            line.split_once('=')
                .filter(|(p, _)| !p.is_empty())
                .map(|(p, v)| (p.to_string(), v.to_string()))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn table_is_the_script() {
        // The exact seven writes of ipv6.sh, nothing more.
        assert_eq!(TABLE.len(), 7);
        assert_eq!(TABLE[0], ("/proc/sys/net/ipv6/conf/all/disable_ipv6", "0"));
        assert_eq!(TABLE[1], ("/proc/sys/net/ipv6/conf/default/disable_ipv6", "0"));
        assert_eq!(TABLE[2], ("/proc/sys/net/ipv6/neigh/default/gc_thresh1", "512"));
        assert_eq!(TABLE[3], ("/proc/sys/net/ipv6/neigh/default/gc_thresh2", "1024"));
        assert_eq!(TABLE[4], ("/proc/sys/net/ipv6/neigh/default/gc_thresh3", "2048"));
        assert_eq!(TABLE[5], ("/proc/sys/net/ipv6/conf/all/router_solicitations", "3"));
        assert_eq!(TABLE[6], ("/proc/sys/net/ipv6/conf/default/router_solicitations", "3"));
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
}
