//! Foreground app detection for Smart Auto.
//!
//! Fast path (the AZenith method): /proc scan for app processes with
//! oom_score_adj == 0 - "the app the user is looking at". Reads a few
//! hundred small files instead of a dumpsys that builds megabytes of
//! ActivityRecord dumps.
//!
//! The controller's own package is never a candidate: the tuning app's
//! process keeps oom_score_adj == 0 through its foreground service long
//! after the user swiped it from recents, so without the exclusion the
//! scan pins Smart Auto on PingPimp itself while the user is actually in
//! Telegram or YouTube. `fg <controller-pkg>` receives that package from
//! the Kotlin layer.
//!
//! When the /proc scan is ambiguous (several distinct top packages - e.g. a
//! visible IME alongside the app) or empty, the dumpsys parser takes over:
//! topResumedActivity/mResumedActivity works from Android 9 up and is the
//! same source fg.sh used.

use crate::procs::top_app_packages;
use std::io::{BufRead, BufReader};
use std::process::{Command, Stdio};

/// What the /proc scan concluded, before any dumpsys fallback. Split out so
/// the exclusion rules stay unit-testable.
#[derive(Debug, PartialEq, Eq)]
pub enum TopDecision {
    /// Exactly one non-controller package is "top".
    Single(String),
    /// Only the controller itself is "top" (user is inside PingPimp): report
    /// it without paying for a dumpsys pass - the caller maps the controller
    /// to the default set anyway.
    Controller,
    /// No adj==0 app at all, or several: dumpsys decides.
    Ambiguous,
}

/// Chooses from the adj==0 package list, ignoring [exclude].
pub fn decide(tops: &[String], exclude: Option<&str>) -> TopDecision {
    let others: Vec<&String> = match exclude {
        Some(x) => tops.iter().filter(|p| p.as_str() != x).collect(),
        None => tops.iter().collect(),
    };
    if others.len() == 1 {
        return TopDecision::Single(others[0].clone());
    }
    if others.is_empty() {
        // With an exclusion and a non-empty scan, the only "top" process was
        // the controller itself. Without an exclusion (or without any top
        // process at all) the scan is simply inconclusive -> dumpsys.
        if exclude.is_some() && !tops.is_empty() {
            return TopDecision::Controller;
        }
        return TopDecision::Ambiguous;
    }
    TopDecision::Ambiguous
}

/// Foreground package for Smart Auto, or "" when nothing could be determined.
/// [exclude] is the controller's own package (see the module doc).
pub fn foreground_package(exclude: Option<&str>) -> String {
    let tops = top_app_packages();
    match decide(&tops, exclude) {
        TopDecision::Single(pkg) => pkg,
        TopDecision::Controller => exclude.unwrap_or_default().to_string(),
        TopDecision::Ambiguous => dumpsys_top_package().unwrap_or_default(),
    }
}

fn in_class(c: u8) -> bool {
    c.is_ascii_alphanumeric() || c == b'_' || c == b'.'
}

/// First word of `[A-Za-z0-9_.]` characters that ends right before a '/' -
/// a faithful port of fg.sh's `grep -o '[A-Za-z0-9_.]*/' | head -n1`
/// extraction (the package of `pkg/.Activity`).
pub fn extract_pkg(line: &str) -> Option<String> {
    let bytes = line.as_bytes();
    let mut run_start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        let c = bytes[i];
        if in_class(c) {
            i += 1;
            continue;
        }
        // A word just ended at position i.
        if c == b'/' && i > run_start {
            return Some(line[run_start..i].to_string());
        }
        i += 1;
        run_start = i;
    }
    None
}

fn marker_line(line: &str) -> bool {
    line.contains("topResumedActivity") || line.contains("mResumedActivity")
}

/// `dumpsys activity activities` parsed streaming: the child is killed after
/// the first matching line, exactly like `grep -m1` closing its stdin.
fn dumpsys_top_package() -> Option<String> {
    let mut child = Command::new("dumpsys")
        .arg("activity")
        .arg("activities")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let out = child.stdout.take()?;
    let mut found = None;
    for line in BufReader::new(out).lines() {
        let line = match line {
            Ok(l) => l,
            Err(_) => break,
        };
        if marker_line(&line) {
            found = extract_pkg(&line);
            break;
        }
    }
    // grep -m1 made dumpsys die of SIGPIPE; do the same explicitly.
    let _ = child.kill();
    let _ = child.wait();
    found
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_top_resumed() {
        let line = "  topResumedActivity=ActivityRecord{5f4c1e u0 com.example.game/.MainActivity t42}";
        assert_eq!(extract_pkg(line).as_deref(), Some("com.example.game"));
    }

    #[test]
    fn extracts_m_resumed() {
        let line = "    mResumedActivity: ActivityRecord{aa12 u0 com.miHoYo.Genshin/.App t7}";
        assert_eq!(extract_pkg(line).as_deref(), Some("com.miHoYo.Genshin"));
    }

    #[test]
    fn no_prefix_words_leak() {
        // "mResumedActivity=" is followed by '=' or ':', never '/', so the
        // marker word itself must never be returned as the package.
        let line = "mResumedActivity=ActivityRecord{xx u0 com.foo/.Bar}";
        assert_eq!(extract_pkg(line).as_deref(), Some("com.foo"));
    }

    #[test]
    fn digits_before_slash_match_grep_too() {
        // grep -o would match "1/" here (digits are in the class); so do we.
        let line = "t=1/2";
        assert_eq!(extract_pkg(line).as_deref(), Some("1"));
    }

    #[test]
    fn no_slash_no_match() {
        assert!(extract_pkg("  mResumedActivity=ActivityRecord{xx u0 com.foo}").is_none());
        assert!(extract_pkg("").is_none());
    }

    #[test]
    fn marker_line_detect() {
        assert!(marker_line("  topResumedActivity=..."));
        assert!(marker_line("mResumedActivity: ..."));
        assert!(!marker_line("mFocusedApp=..."));
    }

    #[test]
    fn decide_single_without_exclusion() {
        let tops = vec!["com.foo".to_string()];
        assert_eq!(decide(&tops, None), TopDecision::Single("com.foo".to_string()));
    }

    #[test]
    fn decide_ambiguous_without_exclusion() {
        // Several adj==0 apps (e.g. visible IME) or none: dumpsys decides.
        assert_eq!(decide(&[], None), TopDecision::Ambiguous);
        let tops = vec!["com.foo".to_string(), "com.bar".to_string()];
        assert_eq!(decide(&tops, None), TopDecision::Ambiguous);
    }

    #[test]
    fn decide_controller_shadowed_by_real_app() {
        // The controller's foreground service holds adj==0 alongside the app
        // the user actually opened: the real app wins without dumpsys.
        let tops = vec!["org.pingpimp".to_string(), "org.telegram.messenger".to_string()];
        assert_eq!(
            decide(&tops, Some("org.pingpimp")),
            TopDecision::Single("org.telegram.messenger".to_string()),
        );
    }

    #[test]
    fn decide_controller_only_top() {
        // Only PingPimp itself is adj==0 (the user is inside the app): report
        // the controller, skip the dumpsys pass.
        let tops = vec!["org.pingpimp".to_string()];
        assert_eq!(decide(&tops, Some("org.pingpimp")), TopDecision::Controller);
    }

    #[test]
    fn decide_controller_plus_ime() {
        // The controller and a visible IME: after the exclusion the IME is
        // the only "top" app left, so it wins - classify() maps an unknown
        // IME package to the default set, which is the safe answer.
        let tops = vec!["com.android.ime".to_string(), "org.pingpimp".to_string()];
        assert_eq!(
            decide(&tops, Some("org.pingpimp")),
            TopDecision::Single("com.android.ime".to_string()),
        );
    }

    #[test]
    fn decide_excluded_and_empty_scan() {
        // Nothing at all is adj==0: dumpsys, even with an exclusion.
        assert_eq!(decide(&[], Some("org.pingpimp")), TopDecision::Ambiguous);
    }
}
