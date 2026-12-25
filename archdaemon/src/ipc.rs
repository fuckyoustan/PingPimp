use std::fs::{self, File};
use std::io;
use std::os::fd::{AsRawFd, OwnedFd};
use std::os::unix::{fs::MetadataExt, net::UnixStream};
use std::path::Path;
use std::process::Command;

fn output(cmd: &str, args: &[&str]) -> Option<String> {
    let out = Command::new(cmd).args(args).output().ok()?;
    out.status
        .success()
        .then(|| String::from_utf8_lossy(&out.stdout).trim().to_owned())
}

fn installed(user: &str, uid: u32) -> Option<()> {
    let info = output(
        "/system/bin/pm",
        &["list", "packages", "-U", "--user", user, "org.pingpimp"],
    )?;
    let expected = format!("package:org.pingpimp uid:{uid}");
    info.lines().any(|l| l.trim() == expected).then_some(())?;
    let apk = output("/system/bin/pm", &["path", "--user", user, "org.pingpimp"])?;
    let path = apk.strip_prefix("package:")?;
    if !path.starts_with("/data/app/") || !path.ends_with("/base.apk") || path.contains('\n') {
        return None;
    }
    let pin = fs::read_to_string("/data/adb/modules/pingtweakd/apk.sha256").ok()?;
    let hash = output("/system/bin/sha256sum", &[path])?;
    (pin.trim().len() == 64 && hash.split_whitespace().next()? == pin.trim()).then_some(())
}

pub fn connect(path: &Path) -> io::Result<File> {
    let stream = UnixStream::connect(path)?;
    let mut peer: libc::ucred = unsafe { std::mem::zeroed() };
    let mut len = std::mem::size_of_val(&peer) as libc::socklen_t;
    if unsafe {
        libc::getsockopt(
            stream.as_raw_fd(),
            libc::SOL_SOCKET,
            libc::SO_PEERCRED,
            (&mut peer as *mut libc::ucred).cast(),
            &mut len,
        )
    } != 0
    {
        return Err(io::Error::last_os_error());
    }
    let user = if path.starts_with("/data/user/10") {
        "10"
    } else {
        "0"
    };
    if peer.uid != fs::symlink_metadata(path)?.uid() || installed(user, peer.uid).is_none() {
        return Err(io::ErrorKind::PermissionDenied.into());
    }
    Ok(OwnedFd::from(stream).into())
}
