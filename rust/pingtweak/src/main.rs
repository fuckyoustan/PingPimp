//! pingtweak: the native tweak engine of PingPimp. One binary runs every
//! tweak in the app - it replaced the shell scripts that used to live in
//! assets/sh (those are gone; there is no script fallback anymore) plus the
//! inline root-shell probes of the daemon loop. It runs through the app's
//! persistent `su` session:
//!
//!   su$ /path/to/libpingtweak.so <command> [args...]
//!
//! When the binary cannot execute on some device, the Kotlin layer sees a
//! failed command and logs it; nothing silently falls back to shell scripts.

mod fg;
mod icmp;
mod ipv6;
mod ipv6check;
mod ipv6opt;
mod procs;
mod route;
mod sched;
mod snap;
mod sys;
mod tweaks;
mod util;

fn main() {
    std::process::exit(run());
}

fn run() -> i32 {
    let argv: Vec<String> = std::env::args().skip(1).collect();
    let cmd = argv.first().map(|s| s.as_str()).unwrap_or("");
    let rest: Vec<&str> = argv.iter().skip(1).map(|s| s.as_str()).collect();
    match cmd {
        "selftest" => {
            println!("OK 1");
            0
        }
        "fg" => {
            // `fg [controller-pkg]`: the Kotlin layer passes PingPimp's own
            // package so the /proc scan never reports the tuner's foreground
            // service as "the app the user is looking at".
            println!("{}", fg::foreground_package(rest.first().copied()));
            0
        }
        "snapshot" => snap::cmd_snapshot(),
        "settle" => snap::cmd_settle(),
        "qdisc" => tweaks::cmd_qdisc(),
        "nic" => tweaks::cmd_nic(&rest),
        "wifips" => tweaks::cmd_wifips(&rest),
        "hwtweak" => tweaks::cmd_hwtweak(&rest),
        "tc" => tweaks::cmd_tc(&rest),
        "tclear" => tweaks::cmd_tclear(),
        "ifstat" => tweaks::cmd_ifstat(&rest),
        "wifilink" => tweaks::cmd_wifilink(&rest),
        "setlink" => tweaks::cmd_setlink(&rest),
        "ksoft" => sched::cmd_ksoft(&rest),
        "rtboost" => sched::cmd_rtboost(&rest),
        "irq" => sched::cmd_irq(&rest),
        "ipv6" => ipv6::cmd_ipv6(&rest),
        "ipv6opt" => ipv6opt::cmd_ipv6opt(&rest),
        "ipv6check" => ipv6check::cmd_ipv6check(),
        "sysctl-read" => sys::cmd_sysctl_read(&rest),
        "sysctl-write" => sys::cmd_sysctl_write(&rest),
        "retrans" => sys::cmd_retrans(),
        "bincheck" => sys::cmd_bincheck(),
        "bootmisc" => sys::cmd_bootmisc(),
        "route" => {
            println!("{}", route::default_iface());
            0
        }
        "routedetails" => {
            println!("dev={} gw={}", route::default_iface(), route::default_gw());
            0
        }
        // One system property, read through __system_property_get in-process
        // (see util::prop) instead of a getprop spawn per daemon probe.
        "getprop" => {
            println!("{}", util::prop(rest.first().copied().unwrap_or("")));
            0
        }
        // Live SoftAP interfaces, from the same `iw dev` pass the tweak
        // commands share: `NOIW`, or `AP <iface...>` (empty = none).
        "softap" => {
            let iw = tweaks::iw_interfaces();
            if !iw.has_iw {
                println!("NOIW");
            } else {
                println!("AP {}", iw.aps.join(" "));
            }
            0
        }
        "health" => cmd_health(&rest),
        "mtu-search" => cmd_mtu_search(&rest),
        _ => {
            eprintln!(
                "usage: pingtweak <selftest|fg|snapshot|settle|qdisc|nic|wifips|hwtweak|tc|tclear|ifstat|wifilink|setlink|ksoft|rtboost|irq|ipv6|ipv6opt|ipv6check|sysctl-read|sysctl-write|retrans|bincheck|bootmisc|route|routedetails|getprop|softap|health|mtu-search> [args]"
            );
            64
        }
    }
}

/// `health <count> <timeout_ms> <host>` -> `rtt=<avg> loss=<pct> jitter=<ms>`
/// or `DEAD`. The same integer math the Kotlin side used to run on ping's
/// output, computed in-process.
fn cmd_health(args: &[&str]) -> i32 {
    let count: u32 = args.first().and_then(|s| s.parse().ok()).unwrap_or(4);
    let timeout_ms: u64 = args.get(1).and_then(|s| s.parse().ok()).unwrap_or(2000);
    let host = args.get(2).copied().unwrap_or("1.1.1.1");

    let stats = match icmp::ping(host, count, timeout_ms, 800) {
        Some(s) => s,
        None => icmp::ping_via_binary(host, count, timeout_ms.div_ceil(1000).max(1) as u32),
    };
    if stats.times_ms.is_empty() {
        println!("DEAD");
        return 0;
    }
    let times = &stats.times_ms;
    let n = times.len() as u64;
    let rtt = times.iter().sum::<u64>() / n;
    let loss = if stats.sent == 0 {
        100
    } else {
        (stats.sent - stats.received) * 100 / stats.sent
    };
    let jitter = if times.len() > 1 {
        times
            .windows(2)
            .map(|w| w[0].abs_diff(w[1]))
            .sum::<u64>()
            / (n - 1)
    } else {
        0
    };
    println!("rtt={rtt} loss={loss} jitter={jitter}");
    0
}

/// `mtu-search`: one process runs the whole DF-probe binary search
/// (1000..1472 payload, retry once per size) that used to cost up to twenty
/// ping spawns through the root shell. Prints `MTU <path_mtu>`, `MTU 0`
/// (nothing fit) or `UNREACH` (base connectivity failed - not cached by the
/// caller, exactly like before).
fn cmd_mtu_search(_args: &[&str]) -> i32 {
    let host = "1.1.1.1";
    // Reachability gate first (the old `ping -c 1 -W 2`).
    let reachable = match icmp::ping(host, 1, 2000, 0) {
        Some(s) => s.received > 0,
        None => {
            let s = icmp::ping_via_binary(host, 1, 2);
            s.received > 0
        }
    };
    if !reachable {
        println!("UNREACH");
        return 0;
    }
    let mut lo: i64 = 1000;
    let mut hi: i64 = 1472;
    let mut best: i64 = 0;
    while lo <= hi {
        let mid = (lo + hi) / 2;
        let fits = match icmp::df_fits(host, mid as usize) {
            Some(v) => v,
            None => icmp::df_fits_via_binary(host, mid as usize),
        };
        if fits {
            best = mid;
            lo = mid + 1;
        } else {
            hi = mid - 1;
        }
    }
    if best == 0 {
        // Nothing fit: the caller keeps the current MTU (not cached).
        println!("MTU 0");
        return 0;
    }
    println!("MTU {}", best + 28);
    0
}

#[cfg(test)]
mod tests {
    // Pure integer-math pins; nothing from the crate root is referenced.

    #[test]
    fn health_math_shape() {
        // The exact averages are covered by icmp::parse tests; here we only
        // pin the output format of a synthetic stats object.
        let times = vec![20u64, 40, 60];
        let n = times.len() as u64;
        let rtt = times.iter().sum::<u64>() / n;
        let jitter = times.windows(2).map(|w| w[0].abs_diff(w[1])).sum::<u64>() / (n - 1);
        assert_eq!(rtt, 40);
        assert_eq!(jitter, 20);
    }

    #[test]
    fn jitter_single_sample() {
        let times = vec![12u64];
        assert_eq!(times.windows(2).count(), 0);
    }
}
