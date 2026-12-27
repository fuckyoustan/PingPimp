use std::fs::{self, File};
use std::io;
use std::os::fd::{AsRawFd, OwnedFd};
use std::os::unix::{fs::MetadataExt, net::UnixStream};
use std::path::Path;

fn output(cmd: &str, args: &[&str]) -> Option<String> {
    let (exit, out) = crate::daemon::execute(Path::new(cmd), args);
    (exit == 0).then_some(out)
}

fn installed(user: &str, uid: u32) -> Option<()> {
    let info = output(
        "/system/bin/pm",
        &["list", "packages", "-U", "--user", user, "org.pingpimp"],
    )?;
    let apk = output("/system/bin/pm", &["path", "--user", user, "org.pingpimp"])?;
    let path = apk.strip_prefix("package:")?;
    if !path.starts_with("/data/app/") || !path.ends_with("/base.apk") || path.contains('\n') {
        return None;
    }
    let pin = fs::read_to_string("/data/adb/modules/pingtweakd/apk.sha256").ok()?;
    let hash = output("/system/bin/sha256sum", &[path])?;
    crate::daemon::identity(uid, &info, pin.trim(), hash.split_whitespace().next()?).then_some(())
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
