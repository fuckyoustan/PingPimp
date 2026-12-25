//! Safe host regression suite: compile directly with `rustc --test tests/portable.rs`.
//! Only util/sys/IPv6 parsing tests run; no device commands are invoked by tests.
#![allow(dead_code)]
#[cfg(windows)]
#[path = "../src/daemon.rs"] mod daemon;
#[path = "../src/util.rs"] mod util;
#[path = "../src/sys.rs"] mod sys;
#[path = "../src/ipv6.rs"] mod ipv6;
#[path = "../src/ipv6opt.rs"] mod ipv6opt;
#[path = "../src/tweaks.rs"] mod tweaks;
mod route {
    pub fn default_iface() -> String { String::new() }
}
mod icmp {
    // Compile-only stub so tweaks::link_alive (crate::icmp) builds on the
    // host; tests never invoke device commands, so no probe ever runs here.
    pub struct PingStats {
        pub sent: u32,
        pub received: u32,
        pub times_ms: Vec<u64>,
    }
    pub fn ping(_host: &str, _count: u32, _timeout_ms: u64, _interval_ms: u64) -> Option<PingStats> {
        None
    }
    pub fn ping_via_binary(_host: &str, _count: u32, _wait_secs: u32) -> PingStats {
        PingStats { sent: 0, received: 0, times_ms: Vec::new() }
    }
}

// Compile a second time with --cfg 'target_os="android"'
// -Aexplicit_builtin_cfgs_in_flags to exercise util's actual Bionic branch.
#[cfg(all(target_os = "android", target_os = "windows"))]
#[no_mangle]
unsafe extern "C" fn __system_property_get(name: *const u8, value: *mut u8) -> i32 {
    let bytes = unsafe { std::ffi::CStr::from_ptr(name.cast()) }.to_bytes();
    let len = bytes.len().min(91);
    unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(), value, len) };
    len as i32
}
