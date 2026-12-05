//! Foreground app detection for Smart Auto.
//!
//! Fast path (the AZenith method): /proc scan for app processes with
//! oom_score_adj == 0 - "the app the user is looking at". Reads a few
//! hundred small files instead of a dumpsys that builds megabytes of
//! ActivityRecord dumps.
//!
//! When the /proc scan is ambiguous (several distinct top packages - e.g. a
//! visible IME alongside the app) or empty, the dumpsys parser takes over:
//! topResumedActivity/mResumedActivity works from Android 9 up and is the
//! same source fg.sh used.

use crate::procs::top_app_packages;
use std::io::{BufRead, BufReader};
use std::process::{Command, Stdio};

pub fn foreground_package() -> String {
    let tops = top_app_packages();
    if tops.len() == 1 {
        return tops[0].clone();
    }
    dumpsys_top_package().unwrap_or_default()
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
}
