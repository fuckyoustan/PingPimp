//! /proc scanning: exact-name process lookup for renice, and the app
//! process table that powers foreground detection (the AZenith method:
//! `oom_score_adj == 0` marks the top app the user is looking at).

use crate::util::read_trim;
use std::fs;
use std::os::unix::fs::MetadataExt;

/// /proc/<pid>/comm of a task, trailing newline trimmed.
pub fn comm_of(pid: i32) -> Option<String> {
    read_trim(&format!("/proc/{pid}/comm"))
}

/// PIDs (TIDs) whose comm starts with `prefix`, e.g. ksoftirqd/.
pub fn pids_with_comm_prefix(prefix: &str) -> Vec<i32> {
    scan_numeric_proc()
        .filter_map(|pid| {
            comm_of(pid)
                .filter(|c| c.starts_with(prefix))
                .map(|_| pid)
        })
        .collect()
}

/// PIDs whose comm equals `name` exactly (pgrep -x semantics; renicing
/// "rildx" alongside "rild" would be a regression).
pub fn pids_with_comm_exact(name: &str) -> Vec<i32> {
    scan_numeric_proc()
        .filter_map(|pid| {
            comm_of(pid).filter(|c| c == name).map(|_| pid)
        })
        .collect()
}

fn scan_numeric_proc() -> impl Iterator<Item = i32> {
    let names: Vec<i32> = fs::read_dir("/proc")
        .map(|rd| {
            rd.flatten()
                .filter_map(|e| e.file_name().to_str().and_then(|n| n.parse::<i32>().ok()))
                .collect()
        })
        .unwrap_or_default();
    names.into_iter()
}

/// setpriority(2) as root; true when the kernel accepted the request.
pub fn renice(pid: i32, nice: i32) -> bool {
    // SAFETY: plain libc call with scalar arguments.
    let rc = unsafe { libc::setpriority(libc::PRIO_PROCESS, pid as libc::id_t, nice) };
    rc == 0
}

/// Base package of a process name: "com.foo.bar:remote" -> "com.foo.bar".
/// Shells, native binaries and zygote helpers are rejected - same rules as
/// the reference implementation.
pub fn base_pkg(name: &str) -> Option<String> {
    let name = name.trim();
    if name.is_empty() || name.contains('/') {
        return None;
    }
    let base = name.split(':').next().unwrap_or(name);
    if !base.contains('.') || base.starts_with('.') || base.ends_with("_zygote") {
        return None;
    }
    Some(base.to_string())
}

/// Package of a running process, from /proc/<pid>/cmdline.
pub fn pkg_of(pid: i32) -> Option<String> {
    let raw = fs::read(format!("/proc/{pid}/cmdline")).ok()?;
    let first = raw.split(|&b| b == 0).next()?;
    let name = String::from_utf8_lossy(first).into_owned();
    base_pkg(&name)
}

/// True for UIDs that belong to installed applications (appId 10000..19999,
/// any Android user). Persistent/system services (uid < 10000) never match,
/// so they cannot shadow the real foreground app.
pub fn is_app_uid(uid: u32) -> bool {
    let app_id = uid % 100_000;
    (10_000..20_000).contains(&app_id)
}

pub fn oom_adj(pid: i32) -> Option<i32> {
    read_trim(&format!("/proc/{pid}/oom_score_adj")).and_then(|v| v.parse().ok())
}

pub struct AppProc {
    /// Kept for debugging callers; the foreground logic needs pkg + adj.
    #[allow(dead_code)]
    pub pid: i32,
    pub pkg: String,
    pub adj: i32,
}

/// Every running process that belongs to a user app, with its
/// oom_score_adj. Reading /proc beats `dumpsys activity activities` by two
/// orders of magnitude in both time and memory.
pub fn scan_apps() -> Vec<AppProc> {
    let mut out = Vec::new();
    for pid in scan_numeric_proc() {
        let Ok(md) = fs::metadata(format!("/proc/{pid}")) else { continue };
        if !is_app_uid(md.uid()) {
            continue;
        }
        let Some(pkg) = pkg_of(pid) else { continue };
        let adj = oom_adj(pid).unwrap_or(999);
        out.push(AppProc { pid, pkg, adj });
    }
    out
}

/// Distinct packages of the adj==0 ("top app") processes, sorted so the
/// caller can make a deterministic choice when several are visible.
pub fn top_app_packages() -> Vec<String> {
    let mut pkgs: Vec<String> = scan_apps()
        .into_iter()
        .filter(|p| p.adj == 0)
        .map(|p| p.pkg)
        .collect();
    pkgs.sort();
    pkgs.dedup();
    pkgs
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base_pkg_rules() {
        assert_eq!(base_pkg("com.foo.bar:remote").as_deref(), Some("com.foo.bar"));
        assert_eq!(base_pkg("com.foo.bar").as_deref(), Some("com.foo.bar"));
        assert_eq!(base_pkg("sh"), None);
        assert_eq!(base_pkg("/system/bin/sh"), None);
        assert_eq!(base_pkg("usap32"), None);
        assert_eq!(base_pkg("usap64_zygote"), None);
        assert_eq!(base_pkg(".hidden"), None);
    }

    #[test]
    fn app_uids() {
        assert!(is_app_uid(10_123)); // user 0 app
        assert!(is_app_uid(110_123)); // user 1 (work profile) app
        assert!(!is_app_uid(101_123)); // user 1, appId 1123: not an app
        assert!(!is_app_uid(1000)); // system
        assert!(!is_app_uid(0)); // root
        assert!(!is_app_uid(90001)); // isolated
    }
}
