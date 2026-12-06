//! Shared helpers: /proc and /sys access, CPU topology masks, external
//! command spawns and Android properties. Everything here is panic-free:
//! a tweak must never take the root shell session down.

use std::fs;
use std::path::Path;
use std::process::{Command, Stdio};

pub fn read_trim(path: &str) -> Option<String> {
    fs::read_to_string(path).ok().map(|s| s.trim().to_string())
}

/// Writes `value` plus a newline, the way `echo` and `sysctl -w` do; kernel
/// parsers accept both with and without it.
pub fn write_sys(path: &str, value: &str) -> bool {
    fs::write(path, format!("{value}\n")).is_ok()
}

/// Directory entry names of `dir`, sorted for deterministic output.
pub fn list_dir_names(dir: &str) -> Vec<String> {
    let mut names: Vec<String> = match fs::read_dir(dir) {
        Ok(rd) => rd.flatten()
            .filter_map(|e| e.file_name().into_string().ok())
            .collect(),
        Err(_) => return Vec::new(),
    };
    names.sort();
    names
}

pub fn path_exists(path: &str) -> bool {
    Path::new(path).exists()
}

// ---------------------------------------------------------------------------
// CPU topology -> hex masks (irq.sh / hwtweak.sh parity)
// ---------------------------------------------------------------------------

/// Parses "0-3,6,7-9" into individual CPU numbers.
pub fn parse_cpu_list(s: &str) -> Vec<u32> {
    let mut out = Vec::new();
    for part in s.split(',') {
        let part = part.trim();
        if part.is_empty() {
            continue;
        }
        if let Some((a, b)) = part.split_once('-') {
            if let (Ok(a), Ok(b)) = (a.trim().parse::<u32>(), b.trim().parse::<u32>()) {
                if a <= b && b - a < 1024 {
                    for c in a..=b {
                        out.push(c);
                    }
                }
            }
        } else if let Ok(c) = part.parse::<u32>() {
            out.push(c);
        }
    }
    out
}

/// Mask of every core listed in /sys/devices/system/cpu/<which> (online|present).
pub fn mask_of_cpu_file(which: &str) -> u64 {
    let s = read_trim(&format!("/sys/devices/system/cpu/{which}")).unwrap_or_default();
    let mut m = 0u64;
    for c in parse_cpu_list(&s) {
        if c < 64 {
            m |= 1u64 << c;
        }
    }
    m
}

/// (cpu, cpuinfo_max_freq) of every CPU directory that exposes a frequency.
pub fn cpu_max_freqs() -> Vec<(u32, u64)> {
    let mut out = Vec::new();
    for name in list_dir_names("/sys/devices/system/cpu") {
        if !name.starts_with("cpu") || name == "cpuidle" || name == "cpufreq" {
            continue;
        }
        let Ok(cpu) = name[3..].parse::<u32>() else { continue };
        let f = read_trim(&format!(
            "/sys/devices/system/cpu/{name}/cpufreq/cpuinfo_max_freq"
        ))
        .and_then(|v| v.parse::<u64>().ok());
        if let Some(freq) = f {
            out.push((cpu, freq));
        }
    }
    out
}

/// Everything strictly faster than the slowest cluster (big.LITTLE aware):
/// prime+big on 1+3+4, the big half on 4+4, everything on uniform SoCs.
/// Mirrors the awk in irq.sh, but pure so it can be tested.
pub fn big_mask(online: &[u32], freqs: &[(u32, u64)]) -> u64 {
    let online: std::collections::HashSet<u32> = online.iter().copied().collect();
    let minf = freqs.iter().map(|(_, f)| *f).min().unwrap_or(0);
    if minf == 0 {
        let mut m = 0u64;
        for c in &online {
            if *c < 64 {
                m |= 1u64 << c;
            }
        }
        return m;
    }
    let mut m = 0u64;
    for (c, f) in freqs {
        if *f > minf && online.contains(c) && *c < 64 {
            m |= 1u64 << c;
        }
    }
    if m == 0 {
        for c in &online {
            if *c < 64 {
                m |= 1u64 << c;
            }
        }
    }
    m
}

/// Lowercase hex without leading zeros, like awk's `printf "%x"`.
pub fn mask_hex(mask: u64) -> String {
    format!("{mask:x}")
}

// ---------------------------------------------------------------------------
// External tools
// ---------------------------------------------------------------------------

/// Runs `cmd` with args, discarding stderr, returning (exit_code, stdout).
/// Exit code -1 covers signals / spawn failures.
pub fn run_quiet(cmd: &str, args: &[&str]) -> Option<(i32, String)> {
    let out = Command::new(cmd)
        .args(args)
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
        .ok()?;
    let code = out.status.code().unwrap_or(-1);
    Some((code, String::from_utf8_lossy(&out.stdout).into_owned()))
}

/// Runs `cmd` with args, capturing stderr as well: unlike [run_quiet] the
/// kernel/tool refusal text survives, which is the difference between a
/// "failed" log line and one that names the reason. Returns
/// (exit_code, stdout, stderr).
pub fn run_capture(cmd: &str, args: &[&str]) -> Option<(i32, String, String)> {
    let out = Command::new(cmd)
        .args(args)
        .stdin(Stdio::null())
        .stderr(Stdio::piped())
        .output()
        .ok()?;
    let code = out.status.code().unwrap_or(-1);
    Some((
        code,
        String::from_utf8_lossy(&out.stdout).into_owned(),
        String::from_utf8_lossy(&out.stderr).into_owned(),
    ))
}

/// PATH lookup plus the standard Android tool locations, so `command -v`
/// semantics survive shells with a stripped PATH.
pub fn tool_path(tool: &str) -> Option<String> {
    if let Ok(path) = std::env::var("PATH") {
        for dir in path.split(':') {
            if dir.is_empty() {
                continue;
            }
            let p = format!("{dir}/{tool}");
            if Path::new(&p).is_file() {
                return Some(p);
            }
        }
    }
    for dir in ["/system/bin", "/system/xbin", "/vendor/bin", "/system_ext/bin"] {
        let p = format!("{dir}/{tool}");
        if Path::new(&p).is_file() {
            return Some(p);
        }
    }
    None
}

pub fn tool_exists(tool: &str) -> bool {
    tool_path(tool).is_some()
}

// ---------------------------------------------------------------------------
// Android properties
// ---------------------------------------------------------------------------

/// Reads a system property without spawning getprop. Bionic exposes
/// __system_property_get since API 1; on other platforms (host tests) the
/// getprop spawn is used instead.
pub fn prop(key: &str) -> String {
    #[cfg(target_os = "android")]
    {
        // SAFETY: name/value are a NUL-terminated key and a >=92-byte buffer,
        // exactly the contract the property service documents.
        unsafe {
            extern "C" {
                fn __system_property_get(name: *const u8, value: *mut u8) -> i32;
            }
            let mut buf = [0u8; 96];
            let n = __system_property_get(key.as_ptr(), buf.as_mut_ptr());
            if n > 0 {
                if let Ok(s) = std::str::from_utf8(&buf[..n as usize]) {
                    return s.to_string();
                }
            }
        }
    }
    run_quiet("getprop", &[key])
        .map(|(_, s)| s.trim().to_string())
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cpu_list() {
        assert_eq!(parse_cpu_list("0-3,6"), vec![0, 1, 2, 3, 6]);
        assert_eq!(parse_cpu_list("7"), vec![7]);
        assert_eq!(parse_cpu_list(""), Vec::<u32>::new());
        assert_eq!(parse_cpu_list("x,3-"), Vec::<u32>::new());
    }

    #[test]
    fn big_mask_4_plus_4() {
        // little cluster 0-3 @1.8GHz, big cluster 4-7 @2.8GHz.
        let online = vec![0, 1, 2, 3, 4, 5, 6, 7];
        let freqs = vec![
            (0, 1800), (1, 1800), (2, 1800), (3, 1800),
            (4, 2800), (5, 2800), (6, 2800), (7, 2800),
        ];
        assert_eq!(big_mask(&online, &freqs), 0xf0);
    }

    #[test]
    fn big_mask_uniform_falls_back_to_all() {
        let online = vec![0, 1];
        let freqs = vec![(0, 2200), (1, 2200)];
        assert_eq!(big_mask(&online, &freqs), 0x3);
    }

    #[test]
    fn big_mask_1_3_4() {
        // prime 7, big 4-6, little 0-3.
        let online = (0..=7).collect::<Vec<u32>>();
        let freqs = vec![
            (0, 1500), (1, 1500), (2, 1500), (3, 1500),
            (4, 2300), (5, 2300), (6, 2300), (7, 3000),
        ];
        assert_eq!(big_mask(&online, &freqs), 0xf0);
    }

    #[test]
    fn mask_hex_format() {
        assert_eq!(mask_hex(0xf0), "f0");
        assert_eq!(mask_hex(1), "1");
        assert_eq!(mask_hex(0), "0");
    }
}
