//! Shared helpers: /proc and /sys access, CPU topology masks, external
//! command spawns and Android properties. Everything here is panic-free:
//! a tweak must never take the root shell session down.

use std::fs::{self, OpenOptions};
use std::io::{Read, Write};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::Path;
use std::process::{Command, Stdio};

pub fn read_trim(path: &str) -> Option<String> {
    fs::read_to_string(path).ok().map(|s| s.trim().to_string())
}

/// True for the kernel control files the tweaks may touch: absolute, under
/// /proc or /sys, no `..` component, no NUL. This binary runs as root, so a
/// path that arrives from an argument or a backup file must never be able to
/// reach /data, /system or any other regular file.
pub fn is_ctl_path(path: &str) -> bool {
    (path.starts_with("/proc/") || path.starts_with("/sys/"))
        && !path.contains('\0')
        && !path.split('/').any(|c| c == "..")
}

/// A network interface name the kernel could have handed out: at most
/// IFNAMSIZ-1 characters, no '/', so it can never climb out of
/// /sys/class/net/<name>/.
pub fn valid_iface(name: &str) -> bool {
    (1..=15).contains(&name.len())
        && name != "."
        && name != ".."
        && !name.starts_with('-') // never an option for iw/tc
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.' | b':'))
}

/// Writes `value` plus a newline, the way `echo` and `sysctl -w` do; kernel
/// parsers accept both with and without it. Only existing control files under
/// /proc and /sys are written: a missing file is a failed write, never a new
/// file owned by root, and a symlink in the last position is not followed.
pub fn write_sys(path: &str, value: &str) -> bool {
    if !is_ctl_path(path) {
        return false;
    }
    match OpenOptions::new()
        .write(true)
        .truncate(true)
        .custom_flags(libc::O_NOFOLLOW)
        .open(path)
    {
        Ok(mut f) => f.write_all(format!("{value}\n").as_bytes()).is_ok(),
        Err(_) => false,
    }
}

/// Reads a backup this binary wrote earlier. The backups live in
/// /data/local/tmp, a directory the `shell` user can write to, so the file is
/// only trusted when it is a regular file owned by the effective user and not
/// writable by group or others. A symlink or a planted file reads as "no
/// backup".
pub fn read_backup(path: &str) -> Option<String> {
    // SAFETY: geteuid(2) has no preconditions.
    let euid = unsafe { libc::geteuid() };
    let meta = fs::symlink_metadata(path).ok()?;
    if !meta.file_type().is_file() || meta.uid() != euid || meta.mode() & 0o022 != 0 {
        return None;
    }
    let mut f = OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW)
        .open(path)
        .ok()?;
    let opened = f.metadata().ok()?;
    if opened.ino() != meta.ino() || opened.dev() != meta.dev() {
        return None; // swapped between the check and the open
    }
    let mut body = String::new();
    f.read_to_string(&mut body).ok()?;
    Some(body)
}

/// Writes a backup file as the effective user (mode 0600). A symlink or a
/// file owned by someone else at that path is removed first, and the file is
/// opened with O_NOFOLLOW, so the write can never be redirected to another
/// file.
pub fn write_backup(path: &str, body: &str) -> bool {
    // SAFETY: geteuid(2) has no preconditions.
    let euid = unsafe { libc::geteuid() };
    if let Ok(meta) = fs::symlink_metadata(path) {
        if (meta.file_type().is_symlink() || meta.uid() != euid || !meta.file_type().is_file())
            && fs::remove_file(path).is_err()
        {
            return false;
        }
    }
    match OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(path)
    {
        Ok(mut f) => f.write_all(body.as_bytes()).is_ok(),
        Err(_) => false,
    }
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
        // A Rust &str is not NUL-terminated: passing key.as_ptr() made the
        // C side read past the end of the key until it happened to meet a 0
        // byte. CString adds the terminator (and refuses an interior NUL).
        let Ok(ckey) = std::ffi::CString::new(key) else {
            return String::new();
        };
        // SAFETY: name is a NUL-terminated key and value a >=92-byte buffer,
        // exactly the contract the property service documents.
        unsafe {
            extern "C" {
                fn __system_property_get(name: *const u8, value: *mut u8) -> i32;
            }
            let mut buf = [0u8; 96];
            let n = __system_property_get(ckey.as_ptr() as *const u8, buf.as_mut_ptr());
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
pub(crate) mod tests {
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

    use std::os::unix::fs::PermissionsExt;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU32, Ordering};

    /// A fresh directory under the system temp dir, unique per call.
    pub(crate) fn scratch(tag: &str) -> PathBuf {
        static N: AtomicU32 = AtomicU32::new(0);
        let dir = std::env::temp_dir().join(format!(
            "pingtweak-test-{}-{}-{}",
            std::process::id(),
            tag,
            N.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn ctl_path_allows_proc_and_sys_only() {
        assert!(is_ctl_path("/proc/sys/net/ipv4/tcp_congestion_control"));
        assert!(is_ctl_path("/sys/class/net/wlan0/mtu"));
        assert!(is_ctl_path("/proc/irq/12/smp_affinity"));
        assert!(!is_ctl_path("/data/local/tmp/x"));
        assert!(!is_ctl_path("/system/etc/hosts"));
        assert!(!is_ctl_path("relative/path"));
        assert!(!is_ctl_path("/proc/../data/x"));
        assert!(!is_ctl_path("/sys/class/net/../../../data/x/mtu"));
        assert!(!is_ctl_path("/proc/sys/\0/x"));
        assert!(!is_ctl_path("/proc"));
    }

    #[test]
    fn iface_names_cannot_climb_out_of_sysfs() {
        for ok in ["wlan0", "rmnet_data0", "v4-rmnet_data1", "ccmni1", "p2p0", "eth0.100"] {
            assert!(valid_iface(ok), "{ok}");
        }
        for bad in ["", ".", "..", "../x", "a/b", "wlan0/..", "a b", "x;y", "-h", "0123456789abcdef"] {
            assert!(!valid_iface(bad), "{bad}");
        }
    }

    #[test]
    fn write_sys_never_creates_or_leaves_proc_and_sys() {
        let dir = scratch("writesys");
        let target = dir.join("created_by_root");
        // Outside /proc and /sys: refused, nothing is created.
        assert!(!write_sys(target.to_str().unwrap(), "pwned"));
        assert!(!target.exists());
        // Traversal out of /sys is refused before the kernel sees it.
        let escape = format!("/sys/class/net/../../..{}/mtu", dir.display());
        assert!(!write_sys(&escape, "1337"));
        assert!(!dir.join("mtu").exists());
        // A control file that does not exist is a failed write, not a new file.
        assert!(!write_sys("/proc/sys/net/definitely/missing/key", "1"));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn backup_roundtrip_and_permissions() {
        let dir = scratch("backup");
        let p = dir.join("b");
        let path = p.to_str().unwrap();
        assert!(write_backup(path, "a=1\n"));
        assert_eq!(read_backup(path).as_deref(), Some("a=1\n"));
        assert_eq!(fs::metadata(&p).unwrap().permissions().mode() & 0o777, 0o600);
        // Group/other writable: not trusted.
        fs::set_permissions(&p, fs::Permissions::from_mode(0o666)).unwrap();
        assert_eq!(read_backup(path), None);
        fs::set_permissions(&p, fs::Permissions::from_mode(0o644)).unwrap();
        assert_eq!(read_backup(path).as_deref(), Some("a=1\n"));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn backup_read_refuses_symlinks_and_write_does_not_follow_them() {
        let dir = scratch("symlink");
        let victim = dir.join("victim");
        fs::write(&victim, "keep me").unwrap();
        let link = dir.join("backup");
        std::os::unix::fs::symlink(&victim, &link).unwrap();
        let path = link.to_str().unwrap();
        assert_eq!(read_backup(path), None);
        // The write replaces the link instead of writing through it.
        assert!(write_backup(path, "new"));
        assert_eq!(fs::read_to_string(&victim).unwrap(), "keep me");
        assert!(!fs::symlink_metadata(&link).unwrap().file_type().is_symlink());
        assert_eq!(read_backup(path).as_deref(), Some("new"));
        fs::remove_dir_all(&dir).unwrap();
    }
}
