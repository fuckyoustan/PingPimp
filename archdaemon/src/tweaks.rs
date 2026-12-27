//! Interface-facing tweaks, translated one-to-one from assets/sh: nic.sh,
//! wifips.sh, hwtweak.sh, tc.sh, tclear.sh, qdisc.sh, plus the small
//! per-interface probes (ifstat, wifilink, setlink) that used to be inline
//! `cat`/`ip link set` round-trips.
//!
//! SoftAP protection rules are kept exactly: a live hotspot interface is
//! never touched by offload, power-save, qdisc or RPS changes. One fix over
//! the scripts: `iw` being present with zero AP interfaces now really means
//! "no AP" (the scripts could not tell that apart from "no iw" and skipped
//! every wlan* interface even in pure client mode).

use crate::route;
use crate::util::{
    cpu_max_freqs, list_dir_names, mask_hex, parse_cpu_list, read_trim, run_capture, run_quiet,
    tool_exists, tool_path, valid_iface, write_sys,
};

// ---------------------------------------------------------------------------
// `iw dev` parsing (one spawn instead of per-interface re-queries)
// ---------------------------------------------------------------------------

pub struct IwIfaces {
    pub has_iw: bool,
    /// (name, type) in iw output order.
    pub pairs: Vec<(String, String)>,
    pub aps: Vec<String>,
}

pub fn iw_interfaces() -> Option<IwIfaces> {
    match tool_path("iw") {
        Some(bin) => probe_iw(
            Some(crate::util::run_bounded(
                std::path::Path::new(&bin),
                &["dev"],
                3,
            )),
            vec![],
        ),
        None => probe_iw(None, data_ifaces()),
    }
}

pub(crate) fn probe_iw(result: Option<(i32, String)>, names: Vec<String>) -> Option<IwIfaces> {
    let out = match result {
        Some((0, out)) => out,
        Some(_) => return None,
        None if names.is_empty() => return None,
        None => {
            let aps = names
                .into_iter()
                .filter(|name| {
                    ["ap", "swlan"].iter().any(|prefix| {
                        name.strip_prefix(prefix)
                            .is_some_and(|s| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit()))
                    })
                })
                .collect();
            return Some(IwIfaces {
                has_iw: false,
                pairs: vec![],
                aps,
            });
        }
    };
    let pairs = parse_iw_pairs(&out)?;
    let aps = pairs
        .iter()
        .filter(|(_, t)| t == "AP" || t == "AP_VLAN" || t == "P2P-GO")
        .map(|(n, _)| n.clone())
        .collect();
    Some(IwIfaces {
        has_iw: true,
        pairs,
        aps,
    })
}

/// "Interface <name>" followed by "type <t>" lines, tab-indented.
fn parse_iw_pairs(text: &str) -> Option<Vec<(String, String)>> {
    let mut out = Vec::new();
    let mut current: Option<String> = None;
    for line in text.lines() {
        let l = line.trim();
        if l == "Interface" || l.starts_with("Interface ") {
            if current.is_some() {
                return None;
            }
            current = Some(l.strip_prefix("Interface ")?.trim().to_string());
        } else if l.starts_with("phy#") || l.starts_with("Unnamed/non-netdev") {
            if current.is_some() {
                return None;
            }
        } else if let Some(rest) = l.strip_prefix("type ") {
            if let Some(n) = current.take() {
                out.push((n, rest.trim().to_string()));
            }
        }
    }
    current.is_none().then_some(out)
}

/// First "type <t>" line of `iw dev <if> info` output.
pub fn parse_iw_type(text: &str) -> Option<String> {
    text.lines()
        .map(str::trim)
        .find_map(|l| l.strip_prefix("type ").map(|s| s.trim().to_string()))
}

/// Shared SoftAP skip set: with iw, only actual AP interfaces are skipped;
/// without iw, conservative name patterns stand in.
pub struct ApSkip {
    pub has_iw: bool,
    pub aps: Vec<String>,
}

impl From<IwIfaces> for ApSkip {
    fn from(iw: IwIfaces) -> Self {
        Self {
            has_iw: iw.has_iw,
            aps: iw.aps,
        }
    }
}

fn is_wlan(n: &str) -> bool {
    n.starts_with("wlan")
}

fn is_wlan_like(n: &str) -> bool {
    n.starts_with("wlan") || n.starts_with("ap") || n.starts_with("swlan") || n.starts_with("p2p")
}

impl ApSkip {
    fn skip(&self, iface: &str, conservative: fn(&str) -> bool) -> bool {
        if self.has_iw {
            self.aps.iter().any(|a| a == iface)
        } else {
            conservative(iface)
        }
    }
}

fn data_ifaces() -> Vec<String> {
    list_dir_names("/sys/class/net")
}

// ---------------------------------------------------------------------------
// qdisc.sh (report-only)
// ---------------------------------------------------------------------------

pub fn cmd_qdisc() -> i32 {
    let path = "/proc/sys/net/core/default_qdisc";
    if std::path::Path::new(path).exists() {
        let cur = read_trim(path)
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "unknown".into());
        println!("QDISC {cur} UNCHANGED");
    } else {
        println!("QDISC none");
    }
    0
}

// ---------------------------------------------------------------------------
// nic.sh - GRO/GSO offload
// ---------------------------------------------------------------------------

pub fn cmd_nic(args: &[&str]) -> i32 {
    let off = args.first().copied() != Some("on");
    if !tool_exists("ethtool") {
        println!("UNSUPPORTED");
        return 0;
    }
    let Some(skip) = iw_interfaces().map(ApSkip::from) else {
        println!("APUNKNOWN");
        return 1;
    };
    let v = if off { "off" } else { "on" };
    let mut ok = 0;
    let mut total = 0;
    for n in data_ifaces() {
        let data = n.starts_with("wlan")
            || n.starts_with("eth")
            || n.starts_with("rmnet")
            || n.starts_with("ccmni")
            || n.starts_with("radio");
        if !data || skip.skip(&n, is_wlan) {
            continue;
        }
        total += 1;
        let ok_run = run_quiet("ethtool", &["-K", &n, "gro", v, "gso", v])
            .map(|(c, _)| c == 0)
            .unwrap_or(false);
        if ok_run {
            ok += 1;
        }
    }
    println!("RESULT {ok} {total}");
    0
}

// ---------------------------------------------------------------------------
// wifips.sh - Wi-Fi client power save
// ---------------------------------------------------------------------------

pub fn cmd_wifips(args: &[&str]) -> i32 {
    let off = args.first().copied() != Some("on");
    let Some(iw) = iw_interfaces() else {
        println!("APUNKNOWN");
        return 1;
    };
    if !iw.has_iw {
        println!("UNSUPPORTED");
        return 0;
    }
    let aps: Vec<&str> = iw.aps.iter().map(|s| s.as_str()).collect();
    let mut target: Option<String> = None;

    let default_if = route::default_iface();
    let default_is_client = !default_if.is_empty()
        && default_if.starts_with("wlan")
        && !aps.contains(&default_if.as_str());
    if default_is_client {
        target = Some(default_if);
    } else {
        // Uplink is not Wi-Fi (or is the AP itself): any managed wlan iface.
        for (n, t) in &iw.pairs {
            if !n.starts_with("wlan") || aps.contains(&n.as_str()) {
                continue;
            }
            if t == "managed" {
                target = Some(n.clone());
                break;
            }
        }
    }

    match target {
        None => println!("SKIP"),
        Some(iface) => {
            let v = if off { "off" } else { "on" };
            // Same absolute-path resolution as iw_interfaces: has_iw was
            // checked, so this always resolves on the reachable code path.
            let bin = tool_path("iw").unwrap_or_else(|| "iw".to_string());
            let accepted = run_quiet(&bin, &["dev", &iface, "set", "power_save", v])
                .map(|(c, _)| c == 0)
                .unwrap_or(false);
            if accepted {
                println!("OK {iface}");
            } else {
                println!("REJECTED {iface}");
            }
        }
    }
    0
}

// ---------------------------------------------------------------------------
// hwtweak.sh - RPS/XPS masks
// ---------------------------------------------------------------------------

fn present_cpus() -> Vec<u32> {
    let s = read_trim("/sys/devices/system/cpu/present").unwrap_or_default();
    parse_cpu_list(&s)
}

/// big.LITTLE mask over the *present* CPUs (hwtweak read present, irq read
/// online - kept that way on purpose).
fn hw_mask() -> u64 {
    let present = present_cpus();
    let m = crate::util::big_mask(&present, &cpu_max_freqs());
    if m != 0 {
        return m;
    }
    // Topology unreadable: plain core count fallback (the .sh's ff/f/3/1).
    match present.len() {
        0 => 0xff,
        n if n >= 8 => 0xff,
        n if n >= 4 => 0xf,
        n if n >= 2 => 0x3,
        _ => 0x1,
    }
}

pub fn cmd_hwtweak(args: &[&str]) -> i32 {
    if args.first().copied() == Some("restore") {
        return hw_restore();
    }
    println!("{}", apply_hw_with(iw_interfaces(), write_sys));
    0
}

pub(crate) fn apply_hw_with(
    iw: Option<IwIfaces>,
    mut write: impl FnMut(&str, &str) -> bool,
) -> String {
    let Some(skip) = iw.map(ApSkip::from) else {
        return "APUNKNOWN".into();
    };
    let mask_s = mask_hex(hw_mask());
    let notice = if skip.has_iw { "" } else { "NOIW\n" };
    let rps = if write("/proc/sys/net/core/rps_sock_flow_entries", "32768") {
        "ok"
    } else {
        "fail"
    };
    for iface in data_ifaces() {
        if iface.starts_with("lo") || iface.starts_with("dummy") || iface.starts_with("ifb") {
            continue;
        }
        if skip.skip(&iface, is_wlan_like) {
            continue;
        }
        // Qualcomm SHS flow steering owns the RX path of rmnet/ccmni: XPS on
        // the TX side stays, RPS would fight it.
        let do_rps = !(iface.starts_with("rmnet")
            || iface.starts_with("ccmni")
            || iface.starts_with("v4-rmnet"));
        for q in list_dir_names(&format!("/sys/class/net/{iface}/queues")) {
            if q.starts_with("rx-") && do_rps {
                let _ = write(
                    &format!("/sys/class/net/{iface}/queues/{q}/rps_cpus"),
                    &mask_s,
                );
                let _ = write(
                    &format!("/sys/class/net/{iface}/queues/{q}/rps_flow_cnt"),
                    "2048",
                );
            }
            if q.starts_with("tx-") {
                let _ = write(
                    &format!("/sys/class/net/{iface}/queues/{q}/xps_cpus"),
                    &mask_s,
                );
            }
        }
    }
    format!("{notice}RPS {rps}\nMASK {mask_s}")
}

fn hw_restore() -> i32 {
    let mut failed = 0;
    for iface in data_ifaces() {
        for q in list_dir_names(&format!("/sys/class/net/{iface}/queues")) {
            if q.starts_with("rx-") {
                if !write_sys(&format!("/sys/class/net/{iface}/queues/{q}/rps_cpus"), "0") {
                    failed += 1;
                }
                let _ = write_sys(
                    &format!("/sys/class/net/{iface}/queues/{q}/rps_flow_cnt"),
                    "0",
                );
            }
            if q.starts_with("tx-") {
                if !write_sys(&format!("/sys/class/net/{iface}/queues/{q}/xps_cpus"), "0") {
                    failed += 1;
                }
            }
        }
    }
    if !write_sys("/proc/sys/net/core/rps_sock_flow_entries", "0") {
        failed += 1;
    }
    println!("RESTORE_FAILED {failed}");
    0
}

// ---------------------------------------------------------------------------
// tc.sh - CAKE / fq_codel shaping on the default-route interface
// ---------------------------------------------------------------------------

fn is_ap_iface(iface: &str) -> bool {
    let out = run_quiet("iw", &["dev", iface, "info"])
        .map(|(_, s)| s)
        .unwrap_or_default();
    matches!(
        parse_iw_type(&out).as_deref(),
        Some("AP") | Some("AP_VLAN") | Some("P2P-GO")
    )
}

/// Physical data NICs only: the default-route lookup can name a clat tunnel
/// (v4-*, owned and rebuilt by clatd on every network change), a VPN tun or
/// another virtual device whose queueing is framework-managed. Grafting a
/// shaper there fights the component that owns the interface - one of the
/// paths behind the CI #138 "no Wi-Fi, no data after enabling Traffic
/// Control" field reports. wlan/eth/rmnet/ccmni/radio covers every real
/// data uplink an Android phone has.
fn shapable_iface(n: &str) -> bool {
    n.starts_with("wlan")
        || n.starts_with("eth")
        || n.starts_with("rmnet")
        || n.starts_with("ccmni")
        || n.starts_with("radio")
}

/// Link liveness around a graft; None when no probe machinery worked at all
/// (raw sockets unavailable AND the ping binary failed to spawn).
fn link_alive(count: u32) -> Option<bool> {
    match crate::icmp::ping("1.1.1.1", count, 2000, 500) {
        Some(s) => Some(s.received > 0),
        None => Some(crate::icmp::ping_via_binary("1.1.1.1", count, 2).received > 0),
    }
}

/// After a root deletion an interface must never sit on noop: mainline
/// kernels reinstate the default qdisc on delete, but this rollback exists
/// precisely because not every vendor kernel can be trusted with that. pfifo
/// is built into every kernel, so it is the universal last resort.
fn restore_pfifo_if_noop(iface: &str) {
    let out = run_quiet("tc", &["qdisc", "show", "dev", iface])
        .map(|(_, s)| s)
        .unwrap_or_default();
    if out.trim().is_empty() || out.contains("qdisc noop") {
        let _ = tc(&[
            "qdisc", "add", "dev", iface, "root", "pfifo", "limit", "1000",
        ]);
    }
}

/// Post-graft safety gate. The qdisc must be visible at the root with our
/// handle, and a link that answered before the graft must still answer after
/// it; otherwise the tree is torn back out so the interface keeps a working
/// transmit path instead of a wedged queue. Returns true when the shaper may
/// stay.
fn verify_or_rollback(iface: &str, kind: &str, alive_before: Option<bool>) -> bool {
    if !root_is_ours(iface, kind) {
        let _ = tc(&["qdisc", "del", "dev", iface, "root"]);
        restore_pfifo_if_noop(iface);
        return false;
    }
    // No before-verdict (link already down, or ICMP is blocked): the
    // structural check above is all that can be asked for.
    if alive_before != Some(true) {
        return true;
    }
    if link_alive(2) != Some(false) {
        return true;
    }
    // Settle round: grafting a root qdisc runs the device through a
    // deactivate/activate cycle, and some vendor WiFi stacks stall their
    // transmit path for seconds after it (queue restart, BA session
    // re-establishment) - the post-fix field log rolled back twice on a
    // wlan0 whose link answered fine again right after each rollback.
    // One bounded retry after a 1.5 s settle separates a transient stall
    // from a wedged tree before the shaper is torn out; a genuinely dead
    // tree still gets rolled back, just ~6 s later.
    std::thread::sleep(std::time::Duration::from_millis(1500));
    if link_alive(2) != Some(false) {
        return true;
    }
    let _ = tc(&["qdisc", "del", "dev", iface, "root"]);
    restore_pfifo_if_noop(iface);
    false
}

fn tc(args: &[&str]) -> bool {
    run_quiet("tc", args).map(|(c, _)| c == 0).unwrap_or(false)
}

/// Record the first diagnostic line of every failed tc stage, tagged with the
/// stage name. The old single-slot buffer kept overwriting itself, so the
/// QDISCFAIL line only ever named the kernel's last refusal (the final
/// fallback) and hid why the earlier shapers were rejected.
fn tc_cap(args: &[&str], stage: &'static str, diags: &mut Vec<(&'static str, String)>) -> bool {
    match run_capture("tc", args) {
        Some((0, _, _)) => true,
        Some((_, _, stderr)) => {
            let first = stderr
                .lines()
                .map(str::trim)
                .find(|s| !s.is_empty())
                .unwrap_or("");
            diags.push((stage, first.to_string()));
            false
        }
        None => {
            diags.push((stage, "tc could not be executed".to_string()));
            false
        }
    }
}

/// One entry per distinct kernel refusal, joined for QDISCFAIL. Stages that
/// hit the same refusal share that entry ("cake|fq_codel|prio: RTNETLINK
/// answers: ..."), so the line both names every reason the chain hit and
/// shows that the later fallbacks actually ran. The previous dedup kept only
/// the first stage per reason, which read as "fq_codel was never tried" on
/// kernels that refuse the whole chain with the same errno.
fn diag_summary(diags: &[(&'static str, String)]) -> String {
    let mut parts: Vec<(Vec<&'static str>, String)> = Vec::new();
    for (stage, reason) in diags {
        if reason.is_empty() {
            continue;
        }
        match parts.iter_mut().find(|(_, r)| *r == *reason) {
            Some((stages, _)) => {
                if !stages.contains(stage) {
                    stages.push(*stage);
                }
            }
            None => parts.push((vec![*stage], reason.clone())),
        }
    }
    let joined = parts
        .iter()
        .map(|(stages, reason)| format!("{}: {}", stages.join("|"), reason))
        .collect::<Vec<_>>()
        .join(" | ");
    if joined.is_empty() {
        "no diagnostics".to_string()
    } else {
        joined
    }
}

/// The `qdisc ...` line that describes the root. Child queues are printed
/// first on some kernels, so the line carrying the `root` token wins and the
/// first line is only the fallback. Never ask `tc qdisc show ... root`: the
/// 2017-era iproute2 on affected ROMs answers `What is "root"?` and exits 1.
fn root_line(show: &str) -> Option<&str> {
    let mut first = None;
    for line in show.lines() {
        let t = line.trim_start();
        if !t.starts_with("qdisc ") {
            continue;
        }
        if t.split_whitespace().any(|w| w == "root") {
            return Some(t);
        }
        first.get_or_insert(t);
    }
    first
}

/// Kind of the root qdisc ("mq" in `qdisc mq 0: root`). None when the output
/// carries no qdisc line at all.
fn root_kind(show: &str) -> Option<&str> {
    root_line(show)?
        .strip_prefix("qdisc ")?
        .split_whitespace()
        .next()
}

/// Driver-owned roots that must never be replaced by one classless shaper:
/// a multiqueue (`mq`/`multiq`) root exposes the driver's own per-queue
/// transmit structure, and `noqueue` is the kernel's deliberate "no queueing"
/// root for devices that expect direct transmit. Replacing either is the one
/// invasive write the Traffic control toggle makes to the live interface;
/// on several vendor kernels it left the link unable to pass any traffic.
fn root_must_be_left_alone(kind: Option<&str>) -> bool {
    matches!(kind, Some("mq") | Some("multiq") | Some("noqueue"))
}

/// What the toggle may do with the root it found.
#[derive(Debug, PartialEq)]
enum ShaperTarget {
    /// Single-queue root: the fixed CAKE -> fq_codel -> fq chain may replace it.
    RootChain,
    /// Driver-owned root: no write at all, not even a temporary probe leaf.
    SkipDriverRoot,
}

fn shaper_target(root_kind: Option<&str>) -> ShaperTarget {
    if root_must_be_left_alone(root_kind) {
        ShaperTarget::SkipDriverRoot
    } else {
        ShaperTarget::RootChain
    }
}

fn root_is_ours(iface: &str, kind: &str) -> bool {
    run_quiet("tc", &["qdisc", "show", "dev", iface])
        .map(|(_, output)| root_ours_kind(&output) == Some(kind))
        .unwrap_or(false)
}

/// Which of the shaper trees this binary builds sits at the root? Takes the
/// `tc qdisc show` output, not a live query, so it stays unit-testable.
/// `prio` stays in the set even though the prio stage is gone: trees built
/// by pre-fix versions must be recognized by the re-apply guard too.
fn root_ours_kind(show_out: &str) -> Option<&'static str> {
    let root = root_line(show_out)?;
    for kind in ["cake", "prio", "fq_codel", "fq"] {
        if root.starts_with(&format!("qdisc {kind} 1:")) {
            return Some(kind);
        }
    }
    None
}

/// Major part of the root handle ("0" in `qdisc mq 0: root`).
fn root_major(root: &str) -> Option<&str> {
    root.split_whitespace().nth(2)?.strip_suffix(':')
}

/// Per-queue class minors behind an `mq` root (1..=N), taken from the child
/// `parent :N` tokens of the full dump. Empty for any other root: those have
/// no classes to attach a leaf to.
fn mq_minors(show: &str) -> Vec<u32> {
    if root_kind(show) != Some("mq") {
        return Vec::new();
    }
    let mut minors: Vec<u32> = Vec::new();
    for line in show.lines() {
        let toks: Vec<&str> = line.split_whitespace().collect();
        if toks.first() != Some(&"qdisc") || toks.contains(&"root") {
            continue;
        }
        let Some(parent) = toks
            .iter()
            .position(|w| *w == "parent")
            .and_then(|i| toks.get(i + 1))
        else {
            continue;
        };
        let Some(minor) = parent
            .rsplit(':')
            .next()
            .and_then(|m| u32::from_str_radix(m, 16).ok())
        else {
            continue;
        };
        if (1..=64).contains(&minor) && !minors.contains(&minor) {
            minors.push(minor);
        }
    }
    minors.sort_unstable();
    minors
}

/// Classid of an mq class (`0:1` when the root handle's major is 0).
fn mq_classid(major: &str, minor: u32) -> String {
    format!("{major}:{minor:x}")
}

/// Handle this app gives the leaf of an mq class (queue 1 -> `10:`).
fn mq_leaf_handle(minor: u32) -> String {
    format!("{minor:x}0:")
}

/// Classless shapers earlier builds may have grafted under mq. The root is
/// never written to any more, so this list is only used to recognise (and
/// remove) leaves left behind by those versions on restore.
const SHAPER_CANDIDATES: [&str; 4] = ["cake", "fq_codel", "fq", "sfq"];

/// True when a child line is a shaper leaf this app grafted onto mq class
/// `minor`; the driver's own children keep handle 0: and are left alone.
fn is_our_mq_leaf(line: &str, minor: u32) -> bool {
    let t = line.trim_start();
    if !SHAPER_CANDIDATES
        .iter()
        .any(|k| t.starts_with(&format!("qdisc {k} ")))
    {
        return false;
    }
    let mut fields = t.split_whitespace();
    fields.nth(2) == Some(mq_leaf_handle(minor).as_str())
        && fields.find(|&token| token == "parent").is_some()
        && fields
            .next()
            .and_then(|id| id.split_once(':'))
            .and_then(|(_, queue)| u32::from_str_radix(queue, 16).ok())
            == Some(minor)
}

fn add_mark_filters(iface: &str) {
    let _ = tc(&[
        "filter",
        "add",
        "dev",
        iface,
        "parent",
        "1:",
        "protocol",
        "ip",
        "prio",
        "1",
        "handle",
        "0x40000000/0x40000000",
        "fw",
        "flowid",
        "1:1",
    ]);
    let _ = tc(&[
        "filter",
        "add",
        "dev",
        iface,
        "parent",
        "1:",
        "protocol",
        "ipv6",
        "prio",
        "1",
        "handle",
        "0x40000000/0x40000000",
        "fw",
        "flowid",
        "1:1",
    ]);
    let _ = tc(&[
        "filter", "add", "dev", iface, "parent", "1:", "protocol", "ip", "prio", "2", "u32",
        "match", "ip", "tos", "0xb8", "0xfc", "flowid", "1:1",
    ]);
}

pub fn cmd_tc(args: &[&str]) -> i32 {
    let act = args.first().copied().unwrap_or("default");
    let limit: u32 = args.get(1).and_then(|s| s.parse().ok()).unwrap_or(1000);
    let flows: u32 = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(1024);

    // Netlink route chain (route.rs): the same answer `ip route get` gives,
    // with zero spawns - and the chain already falls back to that very spawn
    // plus /proc/net/route when the netlink transport itself fails, so it is
    // a strict superset of a bare `ip route get` and does not depend on the
    // `ip` binary being executable.
    let iface = route::default_iface();
    if iface.is_empty() || is_ap_iface(&iface) {
        println!("NOIFACE");
        return 0;
    }
    if !shapable_iface(&iface) {
        // clat (v4-*), VPN tun and friends are framework-managed: never graft
        // on them (the CI #138 no-connectivity reports).
        println!("NOTSHAPABLE {iface}");
        return 0;
    }
    let (limit_s, flows_s, interval, target) = if act == "game" {
        // Stay near stock fq_codel: the old 1ms/10ms/64 dropped good packets.
        ("256".to_string(), "512".to_string(), "50ms", "5ms")
    } else {
        (limit.to_string(), flows.to_string(), "100ms", "5ms")
    };

    // Read the whole dump once: children are printed before the root on some
    // kernels, and `tc qdisc show dev X root` is rejected outright by the
    // 2017-era iproute2 shipped on affected ROMs (`What is "root"?`).
    let dump = run_quiet("tc", &["qdisc", "show", "dev", &iface])
        .map(|(_, s)| s)
        .unwrap_or_default();
    let root_now = root_kind(&dump);
    if shaper_target(root_now) == ShaperTarget::SkipDriverRoot {
        // Not replaced, and not probed either: a temporary leaf on a live mq
        // class is already a write to the driver's queue structure, and a
        // vendor kernel stalled the link after one (field report 2026-12-16,
        // where the log said MQROOT while the probe had written). The kernel
        // default stays exactly as it is.
        println!("MQROOT {iface}");
        return 0;
    }
    // One quiet probe before anything is grafted: a link that answers now
    // must answer after the shaper too, or the shaper is rolled back.
    let alive_before = link_alive(1);
    // Re-apply guard: `qdisc replace ... handle 1:` over a root that already
    // carries one of OUR trees returns EINVAL on mainline kernels (verified
    // in isolation: the identical replace succeeds on a clean root and fails
    // deterministically the moment the root is ours), so every apply after
    // a successful one - profile switches re-shape on every LOW_LATENCY
    // <-> WEAK_NETWORK transition - used to end in QDISCFAIL "kernel
    // rejected every shaper". Deleting our own tree first puts every stage
    // back to clean-root conditions; the noop window this can open is
    // covered by the same pfifo lifeline the rollback relies on.
    if root_ours_kind(&dump).is_some() {
        let _ = tc(&["qdisc", "del", "dev", iface.as_str(), "root"]);
        restore_pfifo_if_noop(&iface);
    }

    let ifr = iface.as_str();
    let mut diags: Vec<(&'static str, String)> = Vec::new();
    let cake_variants: [(&[&str], &'static str); 3] = [
        (&["diffserv4", "nat"], "cake/diffserv4+nat"),
        (&["nat"], "cake/nat"),
        (&[], "cake"),
    ];
    for (variant, stage) in cake_variants {
        let mut cmd = vec![
            "qdisc", "replace", "dev", ifr, "root", "handle", "1:", "cake",
        ];
        cmd.extend_from_slice(variant);
        if tc_cap(&cmd, stage, &mut diags) {
            if !verify_or_rollback(ifr, "cake", alive_before) {
                println!("QDISCROLLBACK {iface}");
                return 0;
            }
            add_mark_filters(ifr);
            println!("CAKE {iface}");
            return 0;
        }
    }

    let fq = [
        "qdisc",
        "replace",
        "dev",
        ifr,
        "root",
        "handle",
        "1:",
        "fq_codel",
        "quantum",
        "1514",
        "limit",
        limit_s.as_str(),
        "flows",
        flows_s.as_str(),
        "interval",
        interval,
        "target",
        target,
        "noecn",
    ];
    if tc_cap(&fq, "fq_codel", &mut diags) {
        if !verify_or_rollback(ifr, "fq_codel", alive_before) {
            println!("QDISCROLLBACK {iface}");
            return 0;
        }
        add_mark_filters(ifr);
        println!("FQCODEL {iface} {limit_s} {target}");
        return 0;
    }

    // Some vendor kernels ship sch_fq (flow-fair, TCP pacing) without
    // fq_codel or cake: the CI #118 device refused the whole cake/
    // fq_codel/prio chain with ENOENT. fq has no bands and no filters, but
    // fair per-flow queuing beats an untouched pfifo_fast root. No mark
    // filters here: fq is classless, so flowid targets do not exist.
    let fqs = [
        "qdisc",
        "replace",
        "dev",
        ifr,
        "root",
        "handle",
        "1:",
        "fq",
        "limit",
        limit_s.as_str(),
    ];
    if tc_cap(&fqs, "fq", &mut diags) {
        if !verify_or_rollback(ifr, "fq", alive_before) {
            println!("QDISCROLLBACK {iface}");
            return 0;
        }
        println!("FQ {iface} {limit_s}");
        return 0;
    }

    // The old prio fallback (root prio + fq_codel leaves) is gone on purpose:
    // its leaves need the very sch_fq_codel the root attempt just proved
    // unavailable, so whenever the stage ran at all it could only end in its
    // own cleanup path - a root-qdisc deletion on the live uplink, the most
    // invasive operation in the chain and the one left behind on devices
    // reporting "cannot connect to Wi-Fi or data" after enabling Traffic
    // Control (CI #138). fq above is the last safe fallback; a kernel with
    // neither fq_codel nor fq simply reports QDISCFAIL and touches nothing.
    println!("QDISCFAIL {iface} ({})", diag_summary(&diags));
    0
}

// ---------------------------------------------------------------------------
// tclear.sh - remove only the qdisc trees this app built
// ---------------------------------------------------------------------------

pub fn cmd_tclear() -> i32 {
    let Some(iw) = iw_interfaces() else {
        println!("APUNKNOWN");
        return 1;
    };
    let names = data_ifaces();
    if names.is_empty() {
        println!("MISS interfaces");
        return 1;
    }
    let mut cleared = 0;
    let mut failed = false;
    for n in names {
        if n == "lo" {
            continue;
        }
        let skip = iw.aps.contains(&n) || (!iw.has_iw && !iw.aps.is_empty() && is_wlan_like(&n));
        match clear_iface(&n, skip, |args| {
            let (code, out) = run_quiet("tc", args)?;
            (code == 0).then_some(out)
        }) {
            Ok(count) => cleared += count,
            Err(reason) => {
                println!("{reason} {n}");
                failed = true;
            }
        }
    }
    if failed {
        return 1;
    }
    println!("CLEARED {cleared} VERIFIED");
    0
}

fn owned_leaves(out: &str) -> Vec<u32> {
    mq_minors(out)
        .into_iter()
        .filter(|&minor| out.lines().any(|l| is_our_mq_leaf(l, minor)))
        .collect()
}

fn clear_iface(
    name: &str,
    skip: bool,
    mut run: impl FnMut(&[&str]) -> Option<String>,
) -> Result<usize, &'static str> {
    let show = ["qdisc", "show", "dev", name];
    let before = run(&show).ok_or("MISS")?;
    let root = root_ours_kind(&before).is_some();
    let leaves = owned_leaves(&before);
    if !root && leaves.is_empty() {
        return if before.trim().is_empty() || root_kind(&before).is_some() {
            Ok(0)
        } else {
            Err("MISS")
        };
    }
    if skip {
        return Err("DEFERRED");
    }
    if root {
        run(&["qdisc", "del", "dev", name, "root"]).ok_or("MISS")?;
    } else {
        let major = root_line(&before).and_then(root_major).ok_or("MISS")?;
        for &minor in &leaves {
            run(&[
                "qdisc",
                "del",
                "dev",
                name,
                "parent",
                &mq_classid(major, minor),
            ])
            .ok_or("MISS")?;
        }
    }
    let mut after = run(&show).ok_or("MISS")?;
    if root && (after.trim().is_empty() || root_kind(&after) == Some("noop")) {
        run(&[
            "qdisc", "add", "dev", name, "root", "pfifo", "limit", "1000",
        ])
        .ok_or("MISS")?;
        after = run(&show).ok_or("MISS")?;
    }
    if matches!(root_kind(&after), None | Some("noop"))
        || root_ours_kind(&after).is_some()
        || !owned_leaves(&after).is_empty()
    {
        return Err("MISS");
    }
    Ok(if root { 1 } else { leaves.len() })
}

// ---------------------------------------------------------------------------
// Per-interface probes and link writes (inline-shell replacements)
// ---------------------------------------------------------------------------

pub fn cmd_ifstat(args: &[&str]) -> i32 {
    let iface = args.first().copied().unwrap_or("");
    if !valid_iface(iface) {
        println!("rx=0 mtu=1500 txq=0");
        return 0;
    }
    let base = format!("/sys/class/net/{iface}");
    let rx = read_trim(&format!("{base}/statistics/rx_bytes"))
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(0);
    let mtu = read_trim(&format!("{base}/mtu"))
        .and_then(|v| v.parse::<i64>().ok())
        .unwrap_or(1500);
    let txq = read_trim(&format!("{base}/tx_queue_len"))
        .and_then(|v| v.parse::<i64>().ok())
        .unwrap_or(0);
    println!("rx={rx} mtu={mtu} txq={txq}");
    0
}

pub fn cmd_wifilink(args: &[&str]) -> i32 {
    let iface = args.first().copied().unwrap_or("");
    if !valid_iface(iface) {
        println!("rssi=0 freq=0");
        return 0;
    }
    let out = run_quiet("iw", &["dev", iface, "link"])
        .map(|(_, s)| s)
        .unwrap_or_default();
    let rssi = parse_kw_i32(&out, "signal:");
    let freq = parse_kw_i32(&out, "freq:");
    println!("rssi={} freq={}", rssi.unwrap_or(0), freq.unwrap_or(0));
    0
}

/// "signal: -52 dBm" -> -52; "freq: 2412" -> 2412.
pub fn parse_kw_i32(text: &str, kw: &str) -> Option<i32> {
    for line in text.lines() {
        let l = line.trim();
        if let Some(rest) = l.strip_prefix(kw) {
            let tok: String = rest
                .trim_start()
                .chars()
                .take_while(|c| c.is_ascii_digit() || *c == '-')
                .collect();
            if let Ok(v) = tok.parse::<i32>() {
                return Some(v);
            }
        }
    }
    None
}

pub fn cmd_setlink(args: &[&str]) -> i32 {
    // setlink <iface> <mtu|txqlen> <n>
    if args.len() < 3 {
        eprintln!("usage: setlink <iface> <mtu|txqlen> <n>");
        return 64;
    }
    let iface = args[0];
    let what = args[1];
    let value = args[2];
    if !valid_iface(iface)
        || value.is_empty()
        || value.len() > 9
        || !value.bytes().all(|b| b.is_ascii_digit())
        || value.parse::<u32>().is_err()
    {
        eprintln!("setlink: invalid interface or value");
        println!("FAIL");
        return 64;
    }
    let path = match what {
        "mtu" => format!("/sys/class/net/{iface}/mtu"),
        "txqlen" => format!("/sys/class/net/{iface}/tx_queue_len"),
        _ => {
            eprintln!("setlink: unknown field {what}");
            return 64;
        }
    };
    if write_sys(&path, value) {
        println!("OK");
        0
    } else {
        println!("FAIL");
        1
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn failed_probe_blocks_hardware_writes() {
        let probe = probe_iw(Some((124, String::new())), vec![]);
        assert!(probe.is_none());
        assert_eq!(
            apply_hw_with(probe, |_, _| panic!("unsafe queue write")),
            "APUNKNOWN"
        );
    }

    #[test]
    fn tclear_requires_confirmed_absence() {
        let ours = "qdisc fq_codel 1: root refcnt 2";
        let mq = "qdisc mq 0: root\nqdisc fq 10: parent :1 limit 1000p";
        for dump in [ours, mq] {
            for (skip, del, after, ok) in [
                (true, true, "", false),
                (false, false, "", false),
                (false, true, dump, false),
                (false, true, "qdisc pfifo_fast 0: root", true),
            ] {
                let mut count = 0;
                let r = clear_iface("wlan0", skip, |args| {
                    if args[1] == "del" {
                        assert!(!skip);
                        return del.then(String::new);
                    }
                    count += 1;
                    Some(if count == 1 { dump } else { after }.into())
                });
                assert_eq!(r.is_ok(), ok, "{dump} skip {skip} del {del}");
            }
        }
        assert!(clear_iface("wlan0", false, |_| None).is_err());
        let other = "qdisc mq 0: root\nqdisc fq 10: parent :2\nqdisc fq 0: parent :1";
        assert_eq!(
            clear_iface("wlan0", false, |args| {
                assert_eq!(args[1], "show");
                Some(other.into())
            }),
            Ok(0)
        );
        assert_eq!(
            clear_iface("wlan0", true, |_| Some("qdisc noqueue 0: root".into())),
            Ok(0)
        );
    }

    #[test]
    fn iw_pairs() {
        let text = "phy#0\n\tInterface wlan0\n\t\tifindex 2\n\t\twdev 0x1\n\t\ttype managed\n\t\tchannel 1 (2412 MHz)\n\tInterface ap0\n\t\tifindex 6\n\t\ttype AP\n";
        let pairs = parse_iw_pairs(text).unwrap();
        assert_eq!(pairs.len(), 2);
        assert_eq!(pairs[0], ("wlan0".into(), "managed".into()));
        assert_eq!(pairs[1], ("ap0".into(), "AP".into()));
    }

    #[test]
    fn iw_type_of_info() {
        let text =
            "Interface ap0\n\tifindex 6\n\twdev 0x100000001\n\taddr 02:..\n\ttype AP\n\tchannel 6";
        assert_eq!(parse_iw_type(text).as_deref(), Some("AP"));
    }

    #[test]
    fn kw_i32() {
        let link = "Connected to aa:bb (on wlan0)\n\tSSID: Home\n\tfreq: 2412\n\tsignal: -52 dBm\n\ttx bitrate: 130.0 MBit/s";
        assert_eq!(parse_kw_i32(link, "signal:"), Some(-52));
        assert_eq!(parse_kw_i32(link, "freq:"), Some(2412));
        assert_eq!(parse_kw_i32(link, "rx bitrate:"), None);
    }

    #[test]
    fn skip_rules() {
        let with_iw = ApSkip {
            has_iw: true,
            aps: vec!["ap0".into()],
        };
        assert!(with_iw.skip("ap0", is_wlan));
        assert!(!with_iw.skip("wlan0", is_wlan)); // client WLAN is fair game
        let no_iw = ApSkip {
            has_iw: false,
            aps: vec![],
        };
        assert!(no_iw.skip("wlan0", is_wlan));
        assert!(no_iw.skip("swlan0", is_wlan_like));
        assert!(!no_iw.skip("rmnet_data0", is_wlan_like));
    }

    #[test]
    fn setlink_rejects_path_traversal_before_opening_a_node() {
        assert_eq!(cmd_setlink(&["../other", "mtu", "1500"]), 64);
        assert_eq!(cmd_setlink(&["wlan0", "txqlen", "not-a-number"]), 64);
    }

    #[test]
    fn shapable_ifaces() {
        for ok in ["wlan0", "eth0", "rmnet_data2", "ccmni0", "radio0"] {
            assert!(shapable_iface(ok), "{ok} should be shapable");
        }
        for bad in [
            "v4-rmnet_data2", // clat: rebuilt by clatd, framework-owned
            "tun0",           // VPN
            "ip6tnl0",
            "dummy0",
            "ifb0",
            "br0",
            "swlan0",
            "ap0",
            "lo",
            "",
        ] {
            assert!(!shapable_iface(bad), "{bad} must never be shaped");
        }
    }

    #[test]
    fn root_ours_kind_matches_only_our_trees() {
        for kind in ["cake", "prio", "fq_codel", "fq"] {
            assert_eq!(
                root_ours_kind(&format!(
                    "qdisc {kind} 1: root refcnt 2 limit 10240p flows 1024"
                )),
                Some(kind),
                "{kind} tree must be recognized for the re-apply guard"
            );
        }
        // Auto handles and foreign qdiscs are not ours: no pre-delete, no
        // root_is_ours match. "qdisc fq 1:" must not fire on an fq_codel
        // line (fq is followed by '_', not a space, in fq_codel).
        assert_eq!(root_ours_kind("qdisc fq_codel 8002: root refcnt 2"), None);
        assert_eq!(root_ours_kind("qdisc fq 8002: root refcnt 2"), None);
        assert_eq!(root_ours_kind("qdisc pfifo_fast 0: root refcnt 2"), None);
        assert_eq!(root_ours_kind("qdisc noop 0: root refcnt 2"), None);
        assert_eq!(root_ours_kind(""), None);
    }

    #[test]
    fn qdiscfail_summary_merges_stages_that_share_a_refusal() {
        // The on-device shape on a kernel with no sched modules: every stage
        // from plain cake on returns the same ENOENT. One shared entry keeps
        // the line short AND proves fq_codel and prio were tried, not skipped.
        let diags = vec![
            (
                "cake/diffserv4+nat",
                "Unknown qdisc \"cake\", hence option \"diffserv4\" is unparsable".to_string(),
            ),
            (
                "cake/nat",
                "Unknown qdisc \"cake\", hence option \"nat\" is unparsable".to_string(),
            ),
            (
                "cake",
                "RTNETLINK answers: No such file or directory".to_string(),
            ),
            (
                "fq_codel",
                "RTNETLINK answers: No such file or directory".to_string(),
            ),
            (
                "prio",
                "RTNETLINK answers: No such file or directory".to_string(),
            ),
        ];
        assert_eq!(
            diag_summary(&diags),
            "cake/diffserv4+nat: Unknown qdisc \"cake\", hence option \"diffserv4\" is unparsable | cake/nat: Unknown qdisc \"cake\", hence option \"nat\" is unparsable | cake|fq_codel|prio: RTNETLINK answers: No such file or directory"
        );
    }

    #[test]
    fn qdiscfail_summary_keeps_distinct_refusals_apart() {
        let diags = vec![
            ("cake", "Specified qdisc kind is unknown".to_string()),
            (
                "fq_codel",
                "RTNETLINK answers: Invalid argument".to_string(),
            ),
            ("prio", "Illegal \"priomap\" element".to_string()),
        ];
        assert_eq!(
            diag_summary(&diags),
            "cake: Specified qdisc kind is unknown | fq_codel: RTNETLINK answers: Invalid argument | prio: Illegal \"priomap\" element"
        );
    }

    #[test]
    fn root_kind_reads_the_kind_of_the_root_qdisc() {
        assert_eq!(root_kind("qdisc mq 0: dev ccmni0 root"), Some("mq"));
        assert_eq!(root_kind("qdisc mq 0: root"), Some("mq"));
        assert_eq!(
            root_kind("qdisc pfifo_fast 0: root refcnt 2 bands 3 priomap 1 2 2 2"),
            Some("pfifo_fast")
        );
        assert_eq!(
            root_kind("qdisc fq_codel 1: dev wlan0 root refcnt 2 limit 1000p"),
            Some("fq_codel")
        );
        assert_eq!(
            root_kind("qdisc noqueue 0: dev dummy0 root refcnt 2"),
            Some("noqueue")
        );
        // Anything that is not a qdisc dump (tc missing, permission denied)
        // must not be mistaken for a root kind.
        assert_eq!(root_kind(""), None);
        assert_eq!(
            root_kind("Cannot talk to rtnetlink: Permission denied"),
            None
        );
    }

    #[test]
    fn driver_owned_roots_are_never_replaced() {
        // Android's Wi-Fi and cellular interfaces carry a multiqueue (mq)
        // root, and tunnel-like interfaces carry noqueue. Replacing those
        // with one classless shaper is the write that killed the link.
        assert!(root_must_be_left_alone(Some("mq")));
        assert!(root_must_be_left_alone(Some("multiq")));
        assert!(root_must_be_left_alone(Some("noqueue")));
        assert!(!root_must_be_left_alone(Some("pfifo_fast")));
        assert!(!root_must_be_left_alone(Some("pfifo")));
        assert!(!root_must_be_left_alone(Some("fq_codel")));
        assert!(!root_must_be_left_alone(Some("cake")));
        assert!(!root_must_be_left_alone(Some("prio")));
        assert!(!root_must_be_left_alone(None));
    }

    #[test]
    fn driver_owned_roots_never_receive_a_shaper_plan() {
        // A driver root is left alone in the strongest sense: not replaced,
        // and not probed with temporary leaves either. Probes are visible to
        // the driver, and a vendor mq class stalled the link after one (field
        // report 2026-12-16): the log said MQROOT while the probe had already
        // written to the live queue.
        assert_eq!(shaper_target(Some("mq")), ShaperTarget::SkipDriverRoot);
        assert_eq!(shaper_target(Some("multiq")), ShaperTarget::SkipDriverRoot);
        assert_eq!(shaper_target(Some("noqueue")), ShaperTarget::SkipDriverRoot);
        assert_eq!(shaper_target(Some("pfifo_fast")), ShaperTarget::RootChain);
        assert_eq!(shaper_target(Some("fq_codel")), ShaperTarget::RootChain);
        assert_eq!(shaper_target(None), ShaperTarget::RootChain);
    }

    #[test]
    fn root_kind_picks_the_root_line_not_a_child() {
        // Some kernels print children before the root; the root is the line
        // carrying the `root` token, never simply the first one.
        let dump = "qdisc pfifo_fast 0: parent :1 bands 3 priomap  1 2 2 2\n\
                    qdisc mq 0: root\n\
                    qdisc clsact ffff: parent ffff:fff1\n";
        assert_eq!(root_kind(dump), Some("mq"));
        assert_eq!(root_line(dump), Some("qdisc mq 0: root"));
        // A dump with no root token at all falls back to the first qdisc line.
        assert_eq!(
            root_line("qdisc fq_codel 8002: parent :1 limit 1000p"),
            Some("qdisc fq_codel 8002: parent :1 limit 1000p")
        );
    }

    #[test]
    fn root_ours_kind_uses_the_root_line() {
        // A child with handle 1: must not make a foreign root look like ours.
        let dump = "qdisc fq_codel 1: parent :2 limit 1000p\nqdisc mq 0: root\n";
        assert_eq!(root_ours_kind(dump), None);
        // Our own tree is still recognised from the full dump, which is the
        // only form the 2017-era tc accepts.
        assert_eq!(
            root_ours_kind("qdisc pfifo_fast 0: parent :1\nqdisc fq_codel 1: root refcnt 2\n"),
            Some("fq_codel")
        );
    }

    #[test]
    fn mq_leaf_targets_come_from_the_root_dump() {
        // Verbatim shape from the phone that reported the CI #138 outage: a
        // driver mq root with one pfifo_fast child per hardware queue.
        let dump = "qdisc mq 0: root\n\
                    qdisc pfifo_fast 0: parent :4 bands 3 priomap  1 2 2 2 1 2 0 0 1 1 1 1 1 1 1 1\n\
                    qdisc pfifo_fast 0: parent :3 bands 3 priomap  1 2 2 2 1 2 0 0 1 1 1 1 1 1 1 1\n\
                    qdisc pfifo_fast 0: parent :2 bands 3 priomap  1 2 2 2 1 2 0 0 1 1 1 1 1 1 1 1\n\
                    qdisc pfifo_fast 0: parent :1 bands 3 priomap  1 2 2 2 1 2 0 0 1 1 1 1 1 1 1 1\n\
                    qdisc clsact ffff: parent ffff:fff1\n";
        assert_eq!(root_major("qdisc mq 0: root"), Some("0"));
        assert_eq!(mq_minors(dump), vec![1, 2, 3, 4]);
        assert_eq!(mq_classid("0", 1), "0:1");
        assert_eq!(mq_leaf_handle(1), "10:");
        assert_eq!(mq_leaf_handle(10), "a0:");
        // Only an mq root exposes per-queue classes: a plain root has no
        // leaves to graft, and a child-only line is not a target either.
        assert!(mq_minors("qdisc pfifo_fast 0: root refcnt 2 bands 3").is_empty());
        assert!(mq_minors("qdisc pfifo_fast 0: parent :1 bands 3").is_empty());
    }

    #[test]
    fn only_our_mq_leaves_are_removed() {
        // Leaves this app grafted onto mq classes carry the queue's own
        // handle (queue 1 -> 10:, queue 2 -> 20:); the driver's default
        // children keep handle 0: and must survive a restore.
        assert!(is_our_mq_leaf(
            "qdisc fq_codel 10: parent :1 limit 1000p",
            1
        ));
        assert!(is_our_mq_leaf("qdisc fq 20: parent :2 limit 1000p", 2));
        assert!(!is_our_mq_leaf(
            "qdisc fq_codel 0: parent :1 limit 1000p",
            1
        ));
        assert!(!is_our_mq_leaf("qdisc pfifo_fast 10: parent :1 bands 3", 1));
    }

    #[test]
    fn our_mq_leaves_include_every_candidate_kind() {
        // Older builds grafted these; restore must still recognise them so an
        // upgrade can remove what the root is never allowed to carry now.
        assert!(is_our_mq_leaf("qdisc cake 10: parent :1 diffserv4", 1));
        assert!(is_our_mq_leaf("qdisc fq 20: parent :2 limit 1000p", 2));
        assert!(is_our_mq_leaf("qdisc sfq 30: parent :3 perturb 10", 3));
        // Vendor children keep handle 0: and are never ours.
        assert!(!is_our_mq_leaf("qdisc cake 0: parent :1 diffserv4", 1));
        assert!(!is_our_mq_leaf("qdisc pfifo_fast 30: parent :3 bands 3", 3));
    }
}
