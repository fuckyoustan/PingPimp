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

pub fn iw_interfaces() -> IwIfaces {
    // Spawn the absolute path, not the bare name: tool_path also scans
    // /vendor/bin and /system_ext/bin, but the process PATH (inherited from
    // the root shell) usually does not, so a bare "iw" could resolve as
    // "present" in the existence check and then fail to spawn.
    let bin = match tool_path("iw") {
        Some(b) => b,
        None => {
            return IwIfaces {
                has_iw: false,
                pairs: Vec::new(),
                aps: Vec::new(),
            }
        }
    };
    let out = run_quiet(&bin, &["dev"])
        .map(|(_, s)| s)
        .unwrap_or_default();
    let pairs = parse_iw_pairs(&out);
    let aps = pairs
        .iter()
        .filter(|(_, t)| t == "AP" || t == "AP_VLAN" || t == "P2P-GO")
        .map(|(n, _)| n.clone())
        .collect();
    IwIfaces {
        has_iw: true,
        pairs,
        aps,
    }
}

/// "Interface <name>" followed by "type <t>" lines, tab-indented.
pub fn parse_iw_pairs(text: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let mut current: Option<String> = None;
    for line in text.lines() {
        let l = line.trim();
        if let Some(rest) = l.strip_prefix("Interface ") {
            current = Some(rest.trim().to_string());
        } else if let Some(rest) = l.strip_prefix("type ") {
            if let Some(n) = &current {
                out.push((n.clone(), rest.trim().to_string()));
            }
        }
    }
    out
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

pub fn ap_skip() -> ApSkip {
    let iw = iw_interfaces();
    ApSkip {
        has_iw: iw.has_iw,
        aps: iw.aps,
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
    let skip = ap_skip();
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
    let iw = iw_interfaces();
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
    let skip = ap_skip();
    let mask_s = mask_hex(hw_mask());
    if !skip.has_iw {
        // Without iw the SoftAP interfaces are invisible: everything that
        // could be one is conservatively left alone.
        println!("NOIW");
    }
    let rps_ok = write_sys("/proc/sys/net/core/rps_sock_flow_entries", "32768");
    if rps_ok {
        println!("RPS ok");
    } else {
        println!("RPS fail");
    }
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
                let _ = write_sys(
                    &format!("/sys/class/net/{iface}/queues/{q}/rps_cpus"),
                    &mask_s,
                );
                let _ = write_sys(
                    &format!("/sys/class/net/{iface}/queues/{q}/rps_flow_cnt"),
                    "2048",
                );
            }
            if q.starts_with("tx-") {
                let _ = write_sys(
                    &format!("/sys/class/net/{iface}/queues/{q}/xps_cpus"),
                    &mask_s,
                );
            }
        }
    }
    println!("MASK {mask_s}");
    0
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
        let _ = tc(&["qdisc", "add", "dev", iface, "root", "pfifo", "limit", "1000"]);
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

/// The classless shapers this app can graft, best first. The order is the
/// preference used when a device accepts more than one of them.
const SHAPER_CANDIDATES: [&str; 4] = ["cake", "fq_codel", "fq", "sfq"];

/// Options that follow `tc qdisc <verb> ... <kind>` for one shaper.
fn shaper_args(kind: &str, limit: &str, flows: &str, interval: &str, target: &str) -> Vec<String> {
    match kind {
        "fq_codel" => [
            "quantum", "1514", "limit", limit, "flows", flows, "interval", interval, "target",
            target, "noecn",
        ]
        .iter()
        .map(|s| s.to_string())
        .collect(),
        "fq" => vec!["limit".to_string(), limit.to_string()],
        _ => Vec::new(),
    }
}

/// Best shaper among the ones the device accepted, or None when the probe
/// found fewer than two. A single accepted qdisc means there is no real
/// choice to make, so the kernel default is left in place.
fn pick_shaper(supported: &[&str]) -> Option<&'static str> {
    let usable: Vec<&'static str> = SHAPER_CANDIDATES
        .iter()
        .copied()
        .filter(|k| supported.contains(k))
        .collect();
    if usable.len() < 2 {
        return None;
    }
    usable.first().copied()
}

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
    t.split_whitespace().nth(2) == Some(mq_leaf_handle(minor).as_str())
}

/// Try one shaper on one mq queue class, then remove it again. The delete only
/// runs when the add succeeded, so a driver child is never touched. The probe
/// uses the same classid/handle the install would use, which also means a
/// failed delete leaves a leaf `is_our_mq_leaf` still recognises.
fn probe_leaf(iface: &str, classid: &str, handle: &str, kind: &str, args: &[String]) -> bool {
    let mut cmd = vec![
        "qdisc", "add", "dev", iface, "parent", classid, "handle", handle, kind,
    ];
    cmd.extend(args.iter().map(String::as_str));
    if !tc(&cmd) {
        return false;
    }
    let _ = tc(&[
        "qdisc", "del", "dev", iface, "parent", classid, "handle", handle,
    ]);
    true
}

/// Qdisc kinds this device actually accepts as an mq leaf. Probing writes one
/// leaf on the last hardware queue and removes it again; the driver's root is
/// never touched, so a refusal costs nothing.
fn supported_shapers(
    iface: &str,
    dump: &str,
    limit: &str,
    flows: &str,
    interval: &str,
    target: &str,
) -> Vec<&'static str> {
    let Some(major) = root_line(dump).and_then(root_major) else {
        return Vec::new();
    };
    let Some(minor) = mq_minors(dump).last().copied() else {
        return Vec::new();
    };
    let classid = mq_classid(major, minor);
    let handle = mq_leaf_handle(minor);
    let mut found = Vec::new();
    for kind in SHAPER_CANDIDATES {
        let args = shaper_args(kind, limit, flows, interval, target);
        if probe_leaf(iface, &classid, &handle, kind, &args) {
            found.push(kind);
        }
    }
    found
}

/// Pick the best shaper this device supports and graft one leaf per mq
/// hardware queue, leaving the driver's root untouched (replacing that root is
/// what took the link down on vendor kernels). Returns the chosen kind, or
/// None when the device supports fewer than two candidates - in that case the
/// kernel default is kept.
fn install_mq_shaper(
    iface: &str,
    dump: &str,
    limit: &str,
    flows: &str,
    interval: &str,
    target: &str,
) -> Option<&'static str> {
    let supported = supported_shapers(iface, dump, limit, flows, interval, target);
    let kind = pick_shaper(&supported)?;
    let major = root_line(dump).and_then(root_major)?;
    let args = shaper_args(kind, limit, flows, interval, target);
    let mut installed = 0;
    for minor in mq_minors(dump) {
        let classid = mq_classid(major, minor);
        let handle = mq_leaf_handle(minor);
        let mut cmd = vec![
            "qdisc",
            "replace",
            "dev",
            iface,
            "parent",
            classid.as_str(),
            "handle",
            handle.as_str(),
            kind,
        ];
        cmd.extend(args.iter().map(String::as_str));
        if tc(&cmd) {
            installed += 1;
        }
    }
    if installed > 0 {
        Some(kind)
    } else {
        None
    }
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
    if root_must_be_left_alone(root_now) {
        // A driver-owned root is never replaced: grafting one classless qdisc
        // over it is what took the link down on vendor kernels. An `mq` root
        // still has shapeable per-queue classes, so probe which qdiscs this
        // device accepts and graft the best of at least two there; with fewer
        // than two the kernel default stays exactly as it is.
        if root_now == Some("mq") {
            if let Some(kind) =
                install_mq_shaper(iface.as_str(), &dump, &limit_s, &flows_s, interval, target)
            {
                println!("SHAPER {iface} {kind}");
                return 0;
            }
        }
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
    let skip = ap_skip();
    let mut cleared = 0;
    for n in data_ifaces() {
        if n == "lo" {
            continue;
        }
        let out = run_quiet("tc", &["qdisc", "show", "dev", &n])
            .map(|(_, s)| s)
            .unwrap_or_default();
        // Only a handle-1: root this app grafted is deleted. Deleting the root
        // of a live SoftAP is what breaks association and DHCP of tethered
        // clients, so that name skip applies to root deletion only.
        if root_ours_kind(&out).is_some() {
            if !skip.skip(&n, is_wlan_like) && tc(&["qdisc", "del", "dev", &n, "root"]) {
                cleared += 1;
                // Belt-and-braces: if this vendor kernel left noop behind
                // instead of reinstating the default, put a pfifo there.
                restore_pfifo_if_noop(&n);
            }
            continue;
        }
        // Leaves grafted onto the driver's mq classes are removed by parent
        // class, one per hardware queue; the mq root itself always stays.
        // Ownership is proven by the handle, so this is a restore, not live
        // shaping, and needs no AP name skip either.
        if root_kind(&out) != Some("mq") {
            continue;
        }
        let Some(major) = root_line(&out).and_then(root_major) else {
            continue;
        };
        for minor in mq_minors(&out) {
            if !out.lines().any(|l| is_our_mq_leaf(l, minor)) {
                continue;
            }
            let classid = mq_classid(major, minor);
            if tc(&["qdisc", "del", "dev", &n, "parent", classid.as_str()]) {
                cleared += 1;
            }
        }
    }
    println!("CLEARED {cleared}");
    0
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
    fn iw_pairs() {
        let text = "phy#0\n\tInterface wlan0\n\t\tifindex 2\n\t\twdev 0x1\n\t\ttype managed\n\t\tchannel 1 (2412 MHz)\n\tInterface ap0\n\t\tifindex 6\n\t\ttype AP\n";
        let pairs = parse_iw_pairs(text);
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
            "tun0",            // VPN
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
                root_ours_kind(&format!("qdisc {kind} 1: root refcnt 2 limit 10240p flows 1024")),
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
        assert_eq!(root_kind("Cannot talk to rtnetlink: Permission denied"), None);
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
        assert!(is_our_mq_leaf("qdisc fq_codel 10: parent :1 limit 1000p", 1));
        assert!(is_our_mq_leaf("qdisc fq 20: parent :2 limit 1000p", 2));
        assert!(!is_our_mq_leaf("qdisc fq_codel 0: parent :1 limit 1000p", 1));
        assert!(!is_our_mq_leaf("qdisc pfifo_fast 10: parent :1 bands 3", 1));
    }

    #[test]
    fn shaper_candidates_are_ranked_best_first() {
        // The list is the only place a shaper is named: probing discovers
        // what this device accepts and the first supported entry wins.
        assert_eq!(SHAPER_CANDIDATES, ["cake", "fq_codel", "fq", "sfq"]);
        assert_eq!(pick_shaper(&["fq", "fq_codel"]), Some("fq_codel"));
        assert_eq!(pick_shaper(&["sfq", "fq"]), Some("fq"));
        assert_eq!(pick_shaper(&["cake", "sfq"]), Some("cake"));
        // A single supported qdisc is not a choice: keep the system default
        // instead of hardcoding one shaper per device.
        assert_eq!(pick_shaper(&[]), None);
        assert_eq!(pick_shaper(&["fq"]), None);
        // Non-candidates (pfifo_fast and friends) never count as support.
        assert_eq!(pick_shaper(&["pfifo_fast", "unknown"]), None);
        assert_eq!(pick_shaper(&["pfifo_fast", "sfq"]), None);
    }

    #[test]
    fn shaper_args_match_the_kind() {
        let fq_codel = shaper_args("fq_codel", "1000", "1024", "100ms", "5ms").join(" ");
        assert!(fq_codel.contains("quantum 1514"));
        assert!(fq_codel.contains("limit 1000"));
        assert!(fq_codel.contains("flows 1024"));
        assert!(fq_codel.contains("interval 100ms"));
        assert!(fq_codel.contains("target 5ms"));
        assert!(fq_codel.contains("noecn"));
        // Plain fq has no quantum/flows/interval knobs.
        assert_eq!(
            shaper_args("fq", "1000", "1024", "100ms", "5ms").join(" "),
            "limit 1000"
        );
        // Classless kinds without tunables add no options at all.
        assert!(shaper_args("cake", "1000", "1024", "100ms", "5ms").is_empty());
        assert!(shaper_args("sfq", "1000", "1024", "100ms", "5ms").is_empty());
        assert!(shaper_args("pfifo_fast", "1000", "1024", "100ms", "5ms").is_empty());
    }

    #[test]
    fn our_mq_leaves_include_every_candidate_kind() {
        // Whatever probing finally installs stays recognisable on restore.
        assert!(is_our_mq_leaf("qdisc cake 10: parent :1 diffserv4", 1));
        assert!(is_our_mq_leaf("qdisc fq 20: parent :2 limit 1000p", 2));
        assert!(is_our_mq_leaf("qdisc sfq 30: parent :3 perturb 10", 3));
        // Vendor children keep handle 0: and are never ours.
        assert!(!is_our_mq_leaf("qdisc cake 0: parent :1 diffserv4", 1));
        assert!(!is_our_mq_leaf("qdisc pfifo_fast 30: parent :3 bands 3", 3));
    }
}
