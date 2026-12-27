use std::cell::RefCell;
use std::fs::{File, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

const CAP: usize = 128 * 1024;
const PAGE: usize = 4096;

#[derive(Clone, Copy)]
pub(super) enum ActivityStatus {
    Success,
    Failed,
    Skip,
    Info,
}

pub(super) struct LogPage {
    pub offset: usize,
    pub total: usize,
    pub next: usize,
    pub text: String,
}

pub(super) struct ActivityLog {
    path: PathBuf,
    // Only one manager connection is served. Pin its bytes across rotation.
    export: RefCell<Option<(String, usize)>>,
}

impl ActivityLog {
    pub fn new(config: &Path) -> Self {
        Self {
            path: config.with_file_name("pingpimp.log"),
            export: RefCell::new(None),
        }
    }

    pub fn append(&self, message: &str, status: ActivityStatus) -> io::Result<()> {
        let label = match status {
            ActivityStatus::Success => "SUCCESS",
            ActivityStatus::Failed => "FAILED",
            ActivityStatus::Skip => "SKIP",
            ActivityStatus::Info => "INFO",
        };
        let line = format!("[{}] {message} | {label}\n", timestamp()?);
        if line.len() > PAGE {
            return Err(super::invalid());
        }
        let mut options = OpenOptions::new();
        options.create(true).write(true).truncate(false);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600).custom_flags(libc::O_NOFOLLOW);
        }
        let mut file = options.open(&self.path)?;
        if file.metadata()?.len() > CAP as u64 {
            file.set_len(0)?;
        } else {
            file.seek(SeekFrom::End(0))?;
        }
        file.write_all(line.as_bytes())
    }

    pub fn page(&self, offset: usize, total: Option<usize>) -> io::Result<LogPage> {
        let mut export = self.export.borrow_mut();
        if total.is_none() {
            if offset != 0 {
                return Err(super::invalid());
            }
            *export = None;
            let mut text = String::new();
            match File::open(&self.path) {
                Ok(file) => {
                    file.take((CAP + PAGE + 1) as u64)
                        .read_to_string(&mut text)?;
                    if text.len() > CAP + PAGE {
                        return Err(super::invalid());
                    }
                }
                Err(e) if e.kind() == io::ErrorKind::NotFound => (),
                Err(e) => return Err(e),
            }
            *export = Some((text, 0));
        }
        let (source, expected) = export.as_mut().ok_or_else(super::invalid)?;
        if offset != *expected || total.is_some_and(|t| t != source.len()) {
            return Err(super::invalid());
        }
        let mut next = (offset + PAGE).min(source.len());
        while !source.is_char_boundary(next) {
            next -= 1;
        }
        let page = LogPage {
            offset,
            total: source.len(),
            next,
            text: source[offset..next].to_owned(),
        };
        *expected = next;
        if next == source.len() {
            *export = None;
        }
        Ok(page)
    }
}

#[cfg(unix)]
fn timestamp() -> io::Result<String> {
    let mut tm = std::mem::MaybeUninit::uninit();
    let tm = unsafe {
        let now = libc::time(std::ptr::null_mut());
        if libc::localtime_r(&now, tm.as_mut_ptr()).is_null() {
            return Err(io::Error::last_os_error());
        }
        tm.assume_init()
    };
    Ok(format!(
        "{:04}-{:02}-{:02} {:02}:{:02}:{:02}",
        tm.tm_year + 1900,
        tm.tm_mon + 1,
        tm.tm_mday,
        tm.tm_hour,
        tm.tm_min,
        tm.tm_sec
    ))
}

#[cfg(windows)]
fn timestamp() -> io::Result<String> {
    extern "system" {
        fn GetLocalTime(time: *mut [u16; 8]);
    }
    let mut time = [0; 8];
    unsafe {
        GetLocalTime(&mut time);
    }
    let [y, m, _, d, h, min, sec, _] = time;
    Ok(format!("{y:04}-{m:02}-{d:02} {h:02}:{min:02}:{sec:02}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::daemon::protocol::{dispatch, State};
    use archconfig::{Object, Parser, Settings, Value};

    fn fixture(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("pp-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn activity_log_uses_main_format_statuses_and_cap() {
        let dir = fixture("format");
        let log = ActivityLog::new(&dir.join("config.json"));
        let file = dir.join("pingpimp.log");
        std::fs::write(&file, "").unwrap();
        for status in [
            ActivityStatus::Success,
            ActivityStatus::Failed,
            ActivityStatus::Skip,
            ActivityStatus::Info,
        ] {
            log.append("wifi", status).unwrap();
        }
        let text = std::fs::read_to_string(file).unwrap();
        assert_eq!(text.lines().count(), 4);
        for (line, status) in text.lines().zip(["SUCCESS", "FAILED", "SKIP", "INFO"]) {
            assert_eq!(
                line.chars()
                    .map(|c| if c.is_ascii_digit() { '0' } else { c })
                    .collect::<String>(),
                format!("[0000-00-00 00:00:00] wifi | {status}")
            );
        }
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn activity_log_truncates_before_append() {
        let dir = fixture("truncate");
        let log = ActivityLog::new(&dir.join("config.json"));
        let file = dir.join("pingpimp.log");
        std::fs::write(&file, vec![b'x'; 128 * 1024]).unwrap();
        log.append("first", ActivityStatus::Info).unwrap();
        assert!(file.metadata().unwrap().len() > 128 * 1024);
        log.append("second", ActivityStatus::Success).unwrap();
        let text = std::fs::read_to_string(file).unwrap();
        assert_eq!(text.len(), 22 + "second | SUCCESS\n".len());
        assert!(text.ends_with("] second | SUCCESS\n"));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn activity_log_pages_reconstruct_utf8_at_the_limit() {
        let dir = fixture("pages");
        let path = dir.join("config.json");
        let mut s = State::open(&path, Settings::from_legacy(&Object::new()).unwrap());
        let source = "é🦀\"\\".repeat(16384);
        let source = format!("x{}", &source[..source.len() - 1]);
        assert_eq!(source.len(), 128 * 1024);
        let file = dir.join("pingpimp.log");
        std::fs::write(&file, &source).unwrap();
        let mut result = String::new();
        while result.len() < source.len() {
            let offset = result.len();
            let pin = if offset == 0 { "" } else { ",\"total\":131072" };
            let reply = dispatch(&format!("REQ 2 log {{\"offset\":{offset}{pin}}}"), &mut s);
            assert!(reply.len() < 65536);
            let page = Parser(reply.strip_prefix("RES 2 0 ").unwrap())
                .object()
                .unwrap();
            assert_eq!(page["offset"], Value::Number(offset as u64));
            assert_eq!(page["total"], Value::Number(131072));
            let Value::Text(text) = &page["text"] else {
                panic!()
            };
            assert!((1..=4096).contains(&text.len()));
            result.push_str(text);
            assert_eq!(page["next"], Value::Number(result.len() as u64));
            if offset == 0 {
                std::fs::write(&file, "rotated").unwrap();
            }
        }
        assert_eq!(source, result);
        assert_eq!(s.sequence, 0);
        for payload in [
            "{}",
            r#"{"offset":1}"#,
            r#"{"offset":2,"total":1}"#,
            r#"{"offset":0,"total":"1"}"#,
            r#"{"offset":0,"path":"x"}"#,
        ] {
            assert!(dispatch(&format!("REQ 2 log {payload}"), &mut s).starts_with("RES 2 64 "));
        }
        std::fs::remove_dir_all(dir).unwrap();
    }
}
