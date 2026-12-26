//! Shared helpers: /proc and /sys access, CPU topology masks, external
//! command spawns and Android properties. Everything here is panic-free:
//! a tweak must never take the root shell session down.

use std::fs;
use std::io::{self, Read, Write};
#[cfg(unix)]
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::Path;
use std::process::{Command, Stdio};

pub fn read_trim(path: &str) -> Option<String> {
    fs::read_to_string(path).ok().map(|s| s.trim().to_string())
}

/// Root I/O is confined to kernel controls; reject traversal and NUL bytes.
pub fn is_ctl_path(path: &str) -> bool {
    (path.starts_with("/proc/") || path.starts_with("/sys/"))
        && !path.contains('\0')
        && !path.split('/').any(|c| c == "..")
}

/// A bounded interface component, never a path or a command-line option.
pub fn valid_iface(name: &str) -> bool {
    (1..=15).contains(&name.len())
        && name != "."
        && name != ".."
        && !name.starts_with('-')
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.' | b':'))
}

/// Missing is distinct from invalid or unreadable. Never follow a planted
/// symlink, trust a writable backup, or accept a hardlink to another file.
pub fn read_backup(path: &str) -> io::Result<Option<String>> {
    let meta = match fs::symlink_metadata(path) {
        Ok(meta) => meta,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(e),
    };
    let invalid = || io::Error::new(io::ErrorKind::InvalidData, "untrusted backup");
    if !trusted_backup(&meta) {
        return Err(invalid());
    }
    let mut options = fs::OpenOptions::new();
    options.read(true);
    #[cfg(unix)]
    options.custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK);
    let file = options.open(path)?;
    let opened = file.metadata()?;
    if !trusted_backup(&opened) {
        return Err(invalid());
    }
    #[cfg(unix)]
    if opened.ino() != meta.ino() || opened.dev() != meta.dev() {
        return Err(invalid());
    }
    let mut body = String::new();
    file.take(1_048_577).read_to_string(&mut body)?;
    if body.len() > 1_048_576 {
        return Err(invalid());
    }
    Ok(Some(body))
}

fn trusted_backup(meta: &fs::Metadata) -> bool {
    if !meta.file_type().is_file() {
        return false;
    }
    #[cfg(unix)]
    {
        // SAFETY: geteuid has no preconditions. Rechecked on the opened fd.
        if meta.uid() != unsafe { libc::geteuid() } || meta.mode() & 0o022 != 0 || meta.nlink() != 1
        {
            return false;
        }
    }
    true
}

/// Publish a new snapshot only. create_new prevents truncation through a
/// symlink, hardlink, or a path swapped after checking. Existing snapshots
/// are never overwritten. Sync both data and the directory before mutation.
pub fn write_backup(path: &str, body: &str) -> bool {
    let mut options = fs::OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    options.mode(0o600).custom_flags(libc::O_NOFOLLOW);
    let Ok(mut file) = options.open(path) else {
        return false;
    };
    let saved = file
        .write_all(body.as_bytes())
        .and_then(|_| file.sync_all())
        .and_then(|_| {
            #[cfg(unix)]
            {
                let parent = Path::new(path)
                    .parent()
                    .filter(|p| !p.as_os_str().is_empty())
                    .unwrap_or(Path::new("."));
                fs::File::open(parent)?.sync_all()?;
            }
            Ok(())
        });
    if saved.is_err() {
        drop(file);
        let _ = fs::remove_file(path);
        return false;
    }
    true
}

/// Writes `value` plus a newline, the way `echo` and `sysctl -w` do; kernel
/// parsers accept both with and without it.
pub fn write_sys(path: &str, value: &str) -> bool {
    // Kernel nodes must already exist. fs::write also creates regular files,
    // which silently turned misspelled paths into successful "kernel" writes.
    if !is_ctl_path(path) {
        return false;
    }
    let mut options = fs::OpenOptions::new();
    options.write(true).truncate(true);
    #[cfg(unix)]
    options.custom_flags(libc::O_NOFOLLOW);
    options
        .open(path)
        .and_then(|mut f| f.write_all(format!("{value}\n").as_bytes()))
        .is_ok()
}

/// Directory entry names of `dir`, sorted for deterministic output.
pub fn list_dir_names(dir: &str) -> Vec<String> {
    let mut names: Vec<String> = match fs::read_dir(dir) {
        Ok(rd) => rd
            .flatten()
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
        let Ok(cpu) = name[3..].parse::<u32>() else {
            continue;
        };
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

pub(crate) fn run_bounded(program: &Path, args: &[&str], seconds: u64) -> (i32, String) {
    use std::{
        thread,
        time::{Duration, Instant},
    };
    let Ok(mut child) = Command::new(program)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
    else {
        return (127, String::new());
    };
    let stdout = child.stdout.take().unwrap();
    let (tx, rx) = std::sync::mpsc::channel();
    thread::spawn(move || {
        let mut bytes = Vec::new();
        if stdout.take(2_097_153).read_to_end(&mut bytes).is_ok() && bytes.len() <= 2_097_152 {
            let _ = tx.send(bytes);
        }
    });
    let deadline = Instant::now() + Duration::from_secs(seconds);
    if let Ok(bytes) = rx.recv_timeout(deadline.saturating_duration_since(Instant::now())) {
        while Instant::now() < deadline {
            match child.try_wait() {
                Ok(Some(status)) => {
                    return (
                        status.code().unwrap_or(1),
                        String::from_utf8_lossy(&bytes).trim_end().into(),
                    )
                }
                Ok(None) => thread::sleep(Duration::from_millis(10)),
                Err(_) => break,
            }
        }
    }
    let _ = child.kill();
    let _ = child.wait();
    (124, String::new())
}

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
    for dir in [
        "/system/bin",
        "/system/xbin",
        "/vendor/bin",
        "/system_ext/bin",
    ] {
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
        let Ok(name) = std::ffi::CString::new(key) else {
            return String::new();
        };
        // SAFETY: name/value are a NUL-terminated key and a >=92-byte buffer,
        // exactly the contract the property service documents.
        unsafe {
            extern "C" {
                fn __system_property_get(name: *const u8, value: *mut u8) -> i32;
            }
            let mut buf = [0u8; 96];
            let n = __system_property_get(name.as_ptr().cast(), buf.as_mut_ptr());
            if n > 0 && (n as usize) < buf.len() {
                if let Ok(s) = std::str::from_utf8(&buf[..n as usize]) {
                    return s.to_string();
                }
            }
        }
    }
    property_fallback(key, run_bounded)
}

fn property_fallback(key: &str, run: impl FnOnce(&Path, &[&str], u64) -> (i32, String)) -> String {
    match run(Path::new("getprop"), &[key], 3) {
        (0, value) => value.trim().to_string(),
        _ => String::new(),
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    #[test]
    fn property_probe_discards_failed_output() {
        assert_eq!(
            property_fallback("gsm.sim.operator.numeric", |_, _, _| (
                124,
                "partial".into()
            )),
            ""
        );
        assert_eq!(
            property_fallback("ro.build.version.sdk", |_, args, seconds| {
                assert_eq!(args, ["ro.build.version.sdk"]);
                assert!(seconds <= 3);
                (0, "34\n".into())
            }),
            "34"
        );
    }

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
            (0, 1800),
            (1, 1800),
            (2, 1800),
            (3, 1800),
            (4, 2800),
            (5, 2800),
            (6, 2800),
            (7, 2800),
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
            (0, 1500),
            (1, 1500),
            (2, 1500),
            (3, 1500),
            (4, 2300),
            (5, 2300),
            (6, 2300),
            (7, 3000),
        ];
        assert_eq!(big_mask(&online, &freqs), 0xf0);
    }

    #[test]
    fn mask_hex_format() {
        assert_eq!(mask_hex(0xf0), "f0");
        assert_eq!(mask_hex(1), "1");
        assert_eq!(mask_hex(0), "0");
    }

    #[test]
    fn sys_write_does_not_create_a_missing_kernel_node() {
        let path = std::env::temp_dir().join(format!("pingtweak-missing-{}", std::process::id()));
        let _ = fs::remove_file(&path);
        assert!(!write_sys(path.to_str().unwrap(), "1"));
        assert!(!path.exists());
    }

    pub(crate) fn scratch(tag: &str) -> std::path::PathBuf {
        static N: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
        let dir = std::env::temp_dir().join(format!(
            "pingtweak-{}-{tag}-{}",
            std::process::id(),
            N.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
        ));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn ctl_paths_and_interface_names_cannot_escape() {
        for path in [
            "/proc/sys/net/ipv4/tcp_congestion_control",
            "/sys/class/net/wlan0/mtu",
            "/proc/irq/12/smp_affinity",
        ] {
            assert!(is_ctl_path(path));
        }
        for path in [
            "/data/local/tmp/x",
            "/system/etc/hosts",
            "relative",
            "/proc/../data/x",
            "/sys/class/net/../../../data/x",
            "/proc/sys/\0/x",
            "/proc",
        ] {
            assert!(!is_ctl_path(path));
        }
        for name in [
            "wlan0",
            "rmnet_data0",
            "v4-rmnet_data1",
            "eth0.100",
            "eth0:1",
        ] {
            assert!(valid_iface(name));
        }
        for name in [
            "",
            ".",
            "..",
            "../x",
            "a/b",
            "wlan0/..",
            "a b",
            "x;y",
            "-h",
            "0123456789abcdef",
        ] {
            assert!(!valid_iface(name));
        }
    }

    #[test]
    fn write_sys_refuses_existing_files_outside_control_roots() {
        let dir = scratch("outside");
        let target = dir.join("victim");
        fs::write(&target, "keep").unwrap();
        assert!(!write_sys(target.to_str().unwrap(), "pwned"));
        assert_eq!(fs::read_to_string(&target).unwrap(), "keep");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn backup_roundtrip_distinguishes_missing_and_invalid_and_never_overwrites() {
        let dir = scratch("backup");
        let path = dir.join("backup");
        assert_eq!(read_backup(path.to_str().unwrap()).unwrap(), None);
        assert!(read_backup(dir.to_str().unwrap()).is_err());
        assert!(write_backup(path.to_str().unwrap(), "a=1\n"));
        assert_eq!(
            read_backup(path.to_str().unwrap()).unwrap().as_deref(),
            Some("a=1\n")
        );
        assert!(!write_backup(path.to_str().unwrap(), "replacement"));
        assert_eq!(fs::read_to_string(&path).unwrap(), "a=1\n");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn backup_write_never_truncates_a_hardlink_target() {
        let dir = scratch("hardlink");
        let target = dir.join("victim");
        let backup = dir.join("backup");
        fs::write(&target, "keep").unwrap();
        fs::hard_link(&target, &backup).unwrap();
        assert!(!write_backup(backup.to_str().unwrap(), "pwned"));
        assert_eq!(fs::read_to_string(&target).unwrap(), "keep");
        #[cfg(unix)]
        assert!(read_backup(backup.to_str().unwrap()).is_err());
        fs::remove_dir_all(dir).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn backup_refuses_symlinks_and_writable_files() {
        use std::os::unix::fs::PermissionsExt;
        let dir = scratch("symlink");
        let target = dir.join("victim");
        let backup = dir.join("backup");
        assert!(write_backup(target.to_str().unwrap(), "keep"));
        assert_eq!(fs::metadata(&target).unwrap().mode() & 0o777, 0o600);
        std::os::unix::fs::symlink(&target, &backup).unwrap();
        assert!(read_backup(backup.to_str().unwrap()).is_err());
        assert!(!write_backup(backup.to_str().unwrap(), "pwned"));
        assert_eq!(fs::read_to_string(&target).unwrap(), "keep");
        fs::set_permissions(&target, fs::Permissions::from_mode(0o666)).unwrap();
        assert!(read_backup(target.to_str().unwrap()).is_err());
        fs::set_permissions(&target, fs::Permissions::from_mode(0o644)).unwrap();
        assert_eq!(
            read_backup(target.to_str().unwrap()).unwrap().as_deref(),
            Some("keep")
        );
        fs::remove_dir_all(dir).unwrap();
    }

    #[cfg(all(target_os = "android", target_os = "windows"))]
    #[test]
    fn property_name_is_nul_terminated_at_the_rust_string_boundary() {
        // The host harness's Bionic fixture echoes the C property name.
        // A backed substring makes the old over-read deterministic and safe.
        let backing = "service.name.trailing\0";
        assert_eq!(prop(&backing[..12]), "service.name");
        assert_eq!(prop("invalid\0name"), "");
    }
}
