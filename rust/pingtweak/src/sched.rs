//! Priority and IRQ tweaks (ksoft.sh, rt_priority.sh, irq.sh): process
//! renicing and /proc/irq affinity writes with zero pgrep/renice/awk spawns.

use crate::procs::{pids_with_comm_exact, pids_with_comm_prefix, renice};
use crate::util::{
    cpu_max_freqs, mask_hex, mask_of_cpu_file, parse_cpu_list, read_trim, write_sys,
};

pub fn cmd_ksoft(args: &[&str]) -> i32 {
    let boost = args.first().copied() != Some("restore");
    let nice = if boost { -20 } else { 0 };
    let mut failed = 0;
    for tid in pids_with_comm_prefix("ksoftirqd") {
        if !renice(tid, nice) {
            failed = 1;
        }
    }
    println!("RESULT {failed}");
    0
}

pub fn cmd_rtboost(args: &[&str]) -> i32 {
    let boost = args.first().copied() != Some("restore");
    let nice = if boost { -10 } else { 0 };
    let mut failed = 0;
    let mut total = 0;
    // Exact names only: `pgrep -f` used to match the tuning shell itself.
    for name in ["rild", "netd"] {
        for pid in pids_with_comm_exact(name) {
            total += 1;
            if !renice(pid, nice) {
                failed += 1;
            }
        }
    }
    println!("RESULT {failed} {total}");
    0
}

/// IRQ numbers of network-relevant interrupt lines (Qualcomm mhi/ipa,
/// MediaTek ccmni, Wi-Fi, USB NCM/RNDIS - "rmnet|ccmni" alone missed half
/// of the modern data path).
pub fn parse_interrupts(text: &str) -> Vec<u32> {
    const KEYWORDS: [&str; 10] = [
        "wlan", "wifi", "rmnet", "ccmni", "mhi", "ipa", "modem", "eth", "ncm", "rndis",
    ];
    let mut out = Vec::new();
    for line in text.lines() {
        let l = line.trim_start();
        let head = l.split(':').next().unwrap_or("");
        let Ok(irq) = head.trim().parse::<u32>() else { continue };
        let low = line.to_lowercase();
        if KEYWORDS.iter().any(|k| low.contains(k)) {
            out.push(irq);
        }
    }
    out
}

pub fn cmd_irq(args: &[&str]) -> i32 {
    let pin = args.first().copied() == Some("pin");
    let online = parse_cpu_list(
        &read_trim("/sys/devices/system/cpu/online").unwrap_or_default(),
    );
    let mask = if pin {
        crate::util::big_mask(&online, &cpu_max_freqs())
    } else {
        mask_of_cpu_file("online")
    };
    let mask_s = mask_hex(mask);
    // Vendor irqbalance reassigns affinity on its own schedule: pinning would
    // be a silent tug of war, so report it and stay out of its way.
    if !pids_with_comm_exact("irqbalance").is_empty() {
        println!("IRQBALANCE");
        println!("RESULT 0 0 {mask_s}");
        return 0;
    }
    let text = read_trim("/proc/interrupts").unwrap_or_default();
    let mut failed = 0;
    let mut total = 0;
    for irq in parse_interrupts(&text) {
        total += 1;
        if !write_sys(&format!("/proc/irq/{irq}/smp_affinity"), &mask_s) {
            failed += 1;
        }
    }
    println!("RESULT {failed} {total} {mask_s}");
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    const IRQS: &str = "           CPU0       CPU1\n\n  27:          0          0   GICv3  51 Edge      wlan\n\n  35:      12345          0   GICv3  70 Edge      mhi_irq_MMIO\n\n  41:          0          0   GICv3  74 Edge      9000000.mdss: ok\n\n  58:          0          0   GICv3  90 Edge      ipa_8mp\n\n  99:          0          0   GICv3 102 Edge      qcom,qmp-a2mb\n\n 111:          0          0   GICv3 110 Edge      ccmni_rt\n\nIPI0:          0          0  CPU wakeup interrupts\n";

    #[test]
    fn network_irqs_only() {
        let irqs = parse_interrupts(IRQS);
        assert_eq!(irqs, vec![27, 35, 58, 111]);
    }

    #[test]
    fn empty_is_fine() {
        assert!(parse_interrupts("").is_empty());
        assert!(parse_interrupts("no numbers here").is_empty());
    }
}
