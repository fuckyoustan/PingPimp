//! Weighted multi-network scheduler, ported from the Go engine.
//!
//! Android gives the app no per-network octet counters, so the port keeps the
//! same model but leaves the link-rate fields at zero (exactly what the Go
//! build did on Android too).

use parking_lot::{Mutex, RwLock};
use rand::Rng;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio_util::sync::CancellationToken;

use crate::limit::{LimitPair, BYTES_PER_MBIT, UDP_FREE};

pub const FAM4: usize = 0;
pub const FAM6: usize = 1;

pub const MIN_WEIGHT: f64 = 0.5;
pub const MIN_MEASURED_PEAK: f64 = 50_000.0;
pub const PROBE_EVERY_UP: Duration = Duration::from_secs(15);
pub const PROBE_EVERY_DOWN: Duration = Duration::from_secs(4);
pub const FLOW_IDLE: Duration = Duration::from_secs(2);
pub const TIMED_OUT_MEMORY: Duration = Duration::from_secs(30);
pub const QUIET_RATE: f64 = 50_000.0;

const RELAXED: Ordering = Ordering::Relaxed;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum LinkState {
    Checking,
    Up,
    Down,
}

impl LinkState {
    pub fn as_str(self) -> &'static str {
        match self {
            LinkState::Checking => "checking",
            LinkState::Up => "up",
            LinkState::Down => "no internet",
        }
    }
}

/// One APP-facing flow. Byte accounting is lock-free; idle time is sampled by
/// the scheduler's one-second tick.
pub struct FlowActivity {
    pub bytes: AtomicI64,
    pub last: AtomicI64,
    pub idle_ms: AtomicI64,
    pub key: String,
}

struct SlotGuard {
    weight: [f64; 2],
    base: f64,
    state: [LinkState; 2],
    last_probe: [Option<Instant>; 2],
    timed_out: [Option<Instant>; 2],
    down_until: [Option<Instant>; 2],
    last_in: [i64; 2],
    last_out: [i64; 2],
    rate_in: [f64; 2],
    rate_out: [f64; 2],
    peak: [f64; 2],
    peak_up: [f64; 2],
    flows: [HashMap<u64, Arc<FlowActivity>>; 2],
    dest: [HashMap<String, i64>; 2],
}

pub struct Slot {
    pub name: String,
    pub handle: AtomicU64,
    present: AtomicBool,
    has: [AtomicBool; 2],
    probing: [AtomicBool; 2],
    pub active: AtomicI64,
    pub total: AtomicI64,
    pub failed: AtomicI64,
    pub act_f: [AtomicI64; 2],
    pub bytes_in: [AtomicI64; 2],
    pub bytes_out: [AtomicI64; 2],
    g: Mutex<SlotGuard>,
    limit: RwLock<Option<Arc<LimitPair>>>,
    flow_token: Mutex<CancellationToken>,
    next_flow_id: AtomicU64,
}

impl Slot {
    fn new(n: &Nic, limit: Option<f64>) -> Arc<Self> {
        let w = if n.weight > 0.0 { n.weight } else { 1.0 };
        let slot = Arc::new(Self {
            name: n.name.clone(),
            handle: AtomicU64::new(n.handle),
            present: AtomicBool::new(true),
            has: [AtomicBool::new(n.v4), AtomicBool::new(n.v6)],
            probing: [AtomicBool::new(false), AtomicBool::new(false)],
            active: AtomicI64::new(0),
            total: AtomicI64::new(0),
            failed: AtomicI64::new(0),
            act_f: [AtomicI64::new(0), AtomicI64::new(0)],
            bytes_in: [AtomicI64::new(0), AtomicI64::new(0)],
            bytes_out: [AtomicI64::new(0), AtomicI64::new(0)],
            g: Mutex::new(SlotGuard {
                weight: [w, w],
                base: w,
                state: [LinkState::Checking; 2],
                last_probe: [None; 2],
                timed_out: [None; 2],
                down_until: [None; 2],
                last_in: [0; 2],
                last_out: [0; 2],
                rate_in: [0.0; 2],
                rate_out: [0.0; 2],
                peak: [0.0; 2],
                peak_up: [0.0; 2],
                flows: [HashMap::new(), HashMap::new()],
                dest: [HashMap::new(), HashMap::new()],
            }),
            limit: RwLock::new(None),
            flow_token: Mutex::new(CancellationToken::new()),
            next_flow_id: AtomicU64::new(1),
        });
        if let Some(mbit) = limit {
            slot.set_limit(mbit);
        }
        slot
    }

    pub fn present(&self) -> bool {
        self.present.load(Ordering::Acquire)
    }

    pub fn has(&self, f: usize) -> bool {
        self.has[f].load(Ordering::Acquire)
    }

    pub fn handle(&self) -> u64 {
        self.handle.load(Ordering::Acquire)
    }

    pub fn limit_mbps(&self) -> f64 {
        self.limit.read().as_ref().map_or(0.0, |p| p.mbit)
    }

    pub fn set_limit(&self, mbit: f64) {
        let pair = if mbit.is_finite() && mbit > 0.0 {
            Some(Arc::new(LimitPair::new(mbit)))
        } else {
            None
        };
        *self.limit.write() = pair;
    }

    /// Paces `n` bytes in one direction (down = from the internet).
    pub async fn throttle(&self, down: bool, n: usize) {
        let Some(pair) = self.limit.read().clone() else {
            return;
        };
        let mut left = n;
        while left > 0 {
            let k = left.min(pair.chunk);
            let wait = pair.take(down, k);
            if !wait.is_zero() {
                tokio::time::sleep(wait).await;
            }
            left -= k;
        }
    }

    /// Small datagrams skip the bucket so latency-sensitive traffic stays fast.
    pub async fn throttle_packet(&self, down: bool, n: usize) {
        if n > UDP_FREE {
            self.throttle(down, n).await;
        }
    }

    /// Counts bytes carried by this network for one family.
    pub fn add(&self, f: usize, down: bool, n: usize) {
        let counter = if down {
            &self.bytes_in[f]
        } else {
            &self.bytes_out[f]
        };
        counter.fetch_add(n as i64, RELAXED);
    }

    fn floor_locked(&self, _g: &SlotGuard, best: f64) -> f64 {
        let lim = self.limit_mbps();
        if lim > 0.0 && best > 0.0 {
            (0.05f64).max(MIN_WEIGHT.min(lim * BYTES_PER_MBIT / best))
        } else {
            MIN_WEIGHT
        }
    }

    fn cap_peak_locked(&self, g: &mut SlotGuard) {
        let lim = self.limit_mbps();
        if lim > 0.0 {
            let cap = lim * BYTES_PER_MBIT;
            g.peak[FAM4] = g.peak[FAM4].min(cap);
            g.peak[FAM6] = g.peak[FAM6].min(cap);
            g.peak_up[FAM4] = g.peak_up[FAM4].min(cap);
            g.peak_up[FAM6] = g.peak_up[FAM6].min(cap);
        }
    }

    pub fn track_key(&self, f: usize, key: &str) -> Arc<FlowActivity> {
        let a = Arc::new(FlowActivity {
            bytes: AtomicI64::new(0),
            last: AtomicI64::new(-1),
            idle_ms: AtomicI64::new(0),
            key: key.to_string(),
        });
        let id = self.next_flow_id.fetch_add(1, RELAXED);
        self.g.lock().flows[f].insert(id, a.clone());
        a
    }

    pub fn untrack(&self, f: usize, a: &Arc<FlowActivity>) {
        // FlowActivity has no id, so remove by pointer identity.
        let mut g = self.g.lock();
        let ptr = Arc::as_ptr(a) as usize;
        g.flows[f].retain(|_, v| Arc::as_ptr(v) as usize != ptr);
    }

    pub fn flow_token(&self) -> CancellationToken {
        self.flow_token.lock().clone()
    }

    pub fn cancel_flows(&self) {
        // Removed/replaced slots are never reused. Keep cancellation sticky
        // for a dial that was in flight when the network disappeared.
        self.flow_token.lock().cancel();
    }

    fn busy_locked(&self, g: &SlotGuard, f: usize) -> i64 {
        let mut n = (self.act_f[f].load(RELAXED) - g.flows[f].len() as i64).max(0);
        for a in g.flows[f].values() {
            if a.idle_ms.load(RELAXED) < FLOW_IDLE.as_millis() as i64 {
                n += 1;
            }
        }
        n
    }

    fn busy_siblings_locked(g: &SlotGuard, f: usize, key: &str) -> i64 {
        let mut n = *g.dest[f].get(key).unwrap_or(&0);
        if n == 0 {
            return 0;
        }
        for a in g.flows[f].values() {
            if a.key == key && a.idle_ms.load(RELAXED) >= FLOW_IDLE.as_millis() as i64 {
                n -= 1;
            }
        }
        n
    }

    fn carrying_locked(g: &SlotGuard, f: usize) -> bool {
        g.rate_in[f] >= MIN_MEASURED_PEAK
            || (g.rate_out[f] >= MIN_MEASURED_PEAK && g.rate_in[f] >= g.rate_out[f] / 100.0)
    }

    fn busy_carrying_locked(g: &SlotGuard) -> bool {
        let in_rate = g.rate_in[FAM4] + g.rate_in[FAM6];
        let out_rate = g.rate_out[FAM4] + g.rate_out[FAM6];
        in_rate >= MIN_MEASURED_PEAK
            || (out_rate >= MIN_MEASURED_PEAK
                && g.rate_in[FAM4] + g.rate_in[FAM6] >= out_rate / 100.0)
    }
}

#[derive(Clone)]
pub struct Nic {
    pub name: String,
    pub handle: u64,
    pub v4: bool,
    pub v6: bool,
    pub weight: f64,
}

struct Inner {
    slots: Vec<Arc<Slot>>,
    auto: bool,
    limits: HashMap<String, f64>,
    uploading: bool,
}

pub struct Scheduler {
    inner: Mutex<Inner>,
}

impl Scheduler {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(Inner {
                slots: Vec::new(),
                auto: true,
                limits: HashMap::new(),
                uploading: false,
            }),
        }
    }

    pub fn set_auto(&self, on: bool) {
        self.inner.lock().auto = on;
    }

    pub fn auto(&self) -> bool {
        self.inner.lock().auto
    }

    pub fn set_limit(&self, name: &str, mbit: f64) {
        let mut inner = self.inner.lock();
        if !mbit.is_finite() || mbit <= 0.0 {
            inner.limits.remove(name);
        } else {
            inner.limits.insert(name.to_string(), mbit);
        }
        for sl in &inner.slots {
            if sl.name == name {
                sl.set_limit(mbit);
            }
        }
    }

    pub fn set_limits(&self, limits: HashMap<String, f64>) {
        let mut inner = self.inner.lock();
        inner.limits = limits
            .into_iter()
            .filter(|(name, mbit)| !name.is_empty() && mbit.is_finite() && *mbit > 0.0)
            .collect();
        for sl in &inner.slots {
            sl.set_limit(*inner.limits.get(&sl.name).unwrap_or(&0.0));
        }
    }

    pub fn update(&self, nics: &[Nic]) {
        let mut inner = self.inner.lock();
        let old_slots = std::mem::take(&mut inner.slots);
        for n in nics {
            // A new handle needs its own slot so old sockets and probes cannot
            // affect the replacement. Adding a family on the same handle keeps
            // existing flows and probe state; the added family is still Checking.
            // Losing a family must replace the slot: relays currently share one
            // cancellation token, so we cannot close only the lost-family flows.
            let existing = old_slots
                .iter()
                .find(|sl| {
                    sl.present()
                        && sl.name == n.name
                        && sl.handle() == n.handle
                        && (!sl.has(FAM4) || n.v4)
                        && (!sl.has(FAM6) || n.v6)
                })
                .cloned();
            let Some(sl) = existing else {
                let limit = inner.limits.get(&n.name).copied();
                inner.slots.push(Slot::new(n, limit));
                continue;
            };
            let mut g = sl.g.lock();
            sl.has[FAM4].store(n.v4, Ordering::Release);
            sl.has[FAM6].store(n.v6, Ordering::Release);
            g.base = if n.weight > 0.0 { n.weight } else { 1.0 };
            if !inner.auto {
                g.weight = [g.base, g.base];
            }
            drop(g);
            inner.slots.push(sl);
        }
        for sl in old_slots {
            if inner.slots.iter().any(|current| Arc::ptr_eq(current, &sl)) {
                continue;
            }
            sl.present.store(false, Ordering::Release);
            // DNS/other UDP sockets don't hold active balancing slots. Cancel
            // them before dropping the scheduler's last reference as well.
            sl.cancel_flows();
            if sl.active.load(RELAXED) > 0 {
                inner.slots.push(sl);
            }
        }
    }

    pub fn acquire_dest(&self, f: usize, tried: &HashSet<String>, dest: &str) -> Option<Arc<Slot>> {
        let inner = self.inner.lock();
        let now = Instant::now();
        let mut tiers: [Vec<Arc<Slot>>; 3] = [Vec::new(), Vec::new(), Vec::new()];
        for sl in &inner.slots {
            if !sl.present() || !sl.has(f) || tried.contains(&sl.name) {
                continue;
            }
            let g = sl.g.lock();
            let t = if g.down_until[f].is_some_and(|t| now < t) || g.state[f] == LinkState::Down {
                2
            } else if g.state[f] == LinkState::Up {
                0
            } else {
                1
            };
            drop(g);
            tiers[t].push(sl.clone());
        }
        let pool = tiers.into_iter().find(|t| !t.is_empty())?;

        let mut max_w = 0.0f64;
        let mut siblings = false;
        for sl in &pool {
            let g = sl.g.lock();
            max_w = max_w.max(g.weight[f]);
            if !dest.is_empty() && Slot::busy_siblings_locked(&g, f, dest) > 0 {
                siblings = true;
            }
        }

        let start = rand::thread_rng().gen_range(0..pool.len());
        let mut best: Option<Arc<Slot>> = None;
        let mut best_score = f64::INFINITY;
        let mut best_sib = 0i64;
        for i in 0..pool.len() {
            let sl = &pool[(start + i) % pool.len()];
            let g = sl.g.lock();
            let (score, sib) = if siblings && max_w > 0.0 {
                let sib = Slot::busy_siblings_locked(&g, f, dest);
                (
                    (sib + 1) as f64 / (g.weight[f] / max_w).max(MIN_WEIGHT),
                    sib,
                )
            } else {
                let load = if inner.auto {
                    sl.busy_locked(&g, f)
                } else {
                    sl.act_f[f].load(RELAXED)
                };
                ((load + 1) as f64 / g.weight[f], 0)
            };
            drop(g);
            if score < best_score || (score == best_score && siblings && sib < best_sib) {
                best = Some(sl.clone());
                best_score = score;
                best_sib = sib;
            }
        }

        let sl = best?;
        sl.active.fetch_add(1, RELAXED);
        sl.act_f[f].fetch_add(1, RELAXED);
        sl.total.fetch_add(1, RELAXED);
        if !dest.is_empty() {
            let mut g = sl.g.lock();
            *g.dest[f].entry(dest.to_string()).or_insert(0) += 1;
        }
        Some(sl)
    }

    pub fn release_for(&self, sl: &Slot, f: usize) {
        sl.active.fetch_sub(1, RELAXED);
        sl.act_f[f].fetch_sub(1, RELAXED);
    }

    pub fn release_dest(&self, sl: &Slot, f: usize, dest: &str) {
        self.release_for(sl, f);
        if dest.is_empty() {
            return;
        }
        let mut g = sl.g.lock();
        if let Some(n) = g.dest[f].get_mut(dest) {
            *n -= 1;
            if *n <= 0 {
                g.dest[f].remove(dest);
            }
        }
    }

    pub fn v6_usable(&self) -> bool {
        let inner = self.inner.lock();
        inner
            .slots
            .iter()
            .any(|sl| sl.present() && sl.has(FAM6) && sl.g.lock().state[FAM6] != LinkState::Down)
    }

    pub fn v6_covers_all(&self) -> bool {
        let inner = self.inner.lock();
        let mut any6 = false;
        for sl in &inner.slots {
            if !sl.present() {
                continue;
            }
            let g = sl.g.lock();
            let has6 = sl.has(FAM6) && g.state[FAM6] != LinkState::Down;
            if has6 {
                any6 = true;
            }
            if sl.has(FAM4) && g.state[FAM4] != LinkState::Down && !has6 {
                return false;
            }
        }
        any6
    }

    pub fn set_state(&self, sl: &Slot, f: usize, up: bool) {
        let now = Instant::now();
        let mut g = sl.g.lock();
        if up {
            g.state[f] = LinkState::Up;
            g.down_until[f] = None;
        } else if Slot::busy_carrying_locked(&g)
            && (Slot::carrying_locked(&g, f)
                || g.timed_out[f].map_or(true, |t| {
                    now.saturating_duration_since(t) >= TIMED_OUT_MEMORY
                }))
        {
            // Set aside while the link is busy; the next regular probe decides.
        } else {
            g.state[f] = LinkState::Down;
        }
    }

    pub fn fail(&self, sl: &Slot, f: usize, cooldown: Duration) {
        sl.g.lock().down_until[f] = Some(Instant::now() + cooldown);
        sl.failed.fetch_add(1, RELAXED);
    }

    pub fn suspect(&self, sl: &Slot, f: usize) {
        sl.g.lock().timed_out[f] = Some(Instant::now());
    }

    /// Returns the (slot, family) pairs that need a probe now and marks them in
    /// flight.
    pub fn probe_due(&self) -> Vec<(Arc<Slot>, usize)> {
        let inner = self.inner.lock();
        let now = Instant::now();
        let mut due = Vec::new();
        for sl in &inner.slots {
            if !sl.present() {
                continue;
            }
            for f in [FAM4, FAM6] {
                if !sl.has(f) || sl.probing[f].load(Ordering::Acquire) {
                    continue;
                }
                let mut g = sl.g.lock();
                let every = match g.state[f] {
                    LinkState::Checking => Duration::ZERO,
                    LinkState::Down => PROBE_EVERY_DOWN,
                    LinkState::Up => PROBE_EVERY_UP,
                };
                let due_now =
                    g.last_probe[f].map_or(true, |t| now.saturating_duration_since(t) >= every);
                if due_now {
                    g.last_probe[f] = Some(now);
                    sl.probing[f].store(true, Ordering::Release);
                    due.push((sl.clone(), f));
                }
            }
        }
        due
    }

    pub fn probe_finished(&self, sl: &Slot, f: usize) {
        sl.probing[f].store(false, Ordering::Release);
    }

    pub fn close_gone(&self) -> usize {
        let gone: Vec<Arc<Slot>> = {
            let inner = self.inner.lock();
            inner
                .slots
                .iter()
                .filter(|sl| !sl.present())
                .cloned()
                .collect()
        };
        let mut n = 0;
        for sl in gone {
            sl.cancel_flows();
            n += 1;
        }
        n
    }

    pub fn tick(&self) {
        self.tick_dt(Duration::from_secs(1));
    }

    pub fn tick_dt(&self, dt: Duration) {
        if dt.is_zero() {
            return;
        }
        let sec = dt.as_secs_f64();
        let mut inner = self.inner.lock();
        let slots = inner.slots.clone();

        let mut tot_in = 0.0f64;
        let mut tot_out = 0.0f64;
        for sl in &slots {
            let g = sl.g.lock();
            for f in [FAM4, FAM6] {
                let bin = sl.bytes_in[f].load(RELAXED);
                let bout = sl.bytes_out[f].load(RELAXED);
                tot_in += (bin - g.last_in[f]) as f64 / sec;
                tot_out += (bout - g.last_out[f]) as f64 / sec;
            }
        }
        if tot_out > MIN_MEASURED_PEAK && tot_out > 1.5 * tot_in {
            inner.uploading = true;
        } else if tot_in > 1.5 * tot_out {
            inner.uploading = false;
        }

        for f in [FAM4, FAM6] {
            let mut busy_sum = 0i64;
            let mut busy_n = 0i64;
            for sl in &slots {
                let g = sl.g.lock();
                for a in g.flows[f].values() {
                    let n = a.bytes.load(RELAXED);
                    if n != a.last.load(RELAXED) {
                        a.idle_ms.store(0, RELAXED);
                    } else {
                        a.idle_ms.fetch_add(dt.as_millis() as i64, RELAXED);
                    }
                    a.last.store(n, RELAXED);
                }
                if sl.present() && sl.has(f) {
                    busy_sum += sl.busy_locked(&g, f);
                    busy_n += 1;
                }
            }

            let mut idle: Vec<usize> = Vec::new();
            let mut max_peak = 0.0f64;
            let mut max_up = 0.0f64;
            let mut live = 0i64;
            for (i, sl) in slots.iter().enumerate() {
                let mut g = sl.g.lock();
                let bin = sl.bytes_in[f].load(RELAXED);
                let bout = sl.bytes_out[f].load(RELAXED);
                g.rate_in[f] = (bin - g.last_in[f]) as f64 / sec;
                g.rate_out[f] = (bout - g.last_out[f]) as f64 / sec;
                g.last_in[f] = bin;
                g.last_out[f] = bout;
                let r = g.rate_in[f] + g.rate_out[f];
                let fair = busy_n == 0 || sl.busy_locked(&g, f) * busy_n >= busy_sum;
                if r >= MIN_MEASURED_PEAK && r >= 0.05 * g.peak[f] && (r >= g.peak[f] || fair) {
                    if g.peak[f] == 0.0 {
                        g.peak[f] = r;
                    } else {
                        let tau = if r < g.peak[f] { 30.0 } else { 2.0 };
                        g.peak[f] += (r - g.peak[f]) * (1.0 - (-sec / tau).exp());
                    }
                } else {
                    idle.push(i);
                }
                sl.cap_peak_locked(&mut g);
                if g.rate_out[f] >= 0.05 * g.peak_up[f] {
                    g.peak_up[f] = g.rate_out[f].max(g.peak_up[f] * 0.97);
                }
                if !sl.present() || !sl.has(f) {
                    continue;
                }
                live += 1;
                max_peak = max_peak.max(g.peak[f]);
                max_up = max_up.max(g.peak_up[f]);
            }

            for sl in &slots {
                if !sl.present() || !sl.has(f) {
                    continue;
                }
                let mut g = sl.g.lock();
                if g.peak_up[f] > 0.0 && g.rate_out[f] < 0.05 * g.peak_up[f] {
                    g.peak_up[f] = (g.peak_up[f] * 1.03).min(g.peak_up[f].max(0.5 * max_up));
                }
            }

            for i in idle {
                let sl = &slots[i];
                let mut g = sl.g.lock();
                if sl.present() && sl.has(f) && g.peak[f] > 0.0 {
                    g.peak[f] = (g.peak[f] * 1.03).min(g.peak[f].max(0.5 * max_peak));
                    sl.cap_peak_locked(&mut g);
                }
            }

            let mut measured = true;
            for sl in &slots {
                if sl.present() && sl.has(f) && sl.g.lock().peak[f] < MIN_MEASURED_PEAK {
                    measured = false;
                    break;
                }
            }
            let mut up_measured = max_up > 0.0;
            for sl in &slots {
                if sl.present() && sl.has(f) && sl.g.lock().peak_up[f] < MIN_MEASURED_PEAK / 2.0 {
                    up_measured = false;
                    break;
                }
            }
            if !inner.auto {
                continue;
            }
            for sl in &slots {
                if !sl.present() || !sl.has(f) {
                    continue;
                }
                let mut g = sl.g.lock();
                g.weight[f] = if live < 2 || !measured {
                    if g.base > 0.0 {
                        g.base
                    } else {
                        1.0
                    }
                } else if inner.uploading && up_measured {
                    sl.floor_locked(&g, max_up).max(g.peak_up[f] / max_up)
                } else {
                    sl.floor_locked(&g, max_peak).max(g.peak[f] / max_peak)
                };
            }
        }
    }

    pub fn snapshot(&self) -> Vec<SlotStats> {
        let slots = self.inner.lock().slots.clone();
        let mut out = Vec::with_capacity(slots.len());
        for sl in slots {
            let g = sl.g.lock();
            out.push(SlotStats {
                name: sl.name.clone(),
                state: if sl.has(FAM4) {
                    g.state[FAM4].as_str().to_string()
                } else {
                    "-".to_string()
                },
                state6: if sl.has(FAM6) {
                    g.state[FAM6].as_str().to_string()
                } else {
                    "-".to_string()
                },
                active: sl.active.load(RELAXED),
                total: sl.total.load(RELAXED),
                failed: sl.failed.load(RELAXED),
                bytes_in: sl.bytes_in[FAM4].load(RELAXED) + sl.bytes_in[FAM6].load(RELAXED),
                bytes_out: sl.bytes_out[FAM4].load(RELAXED) + sl.bytes_out[FAM6].load(RELAXED),
                rate_in: g.rate_in[FAM4] + g.rate_in[FAM6],
                rate_out: g.rate_out[FAM4] + g.rate_out[FAM6],
                weight: g.weight[FAM4],
                present: sl.present(),
                limit_mbps: sl.limit_mbps(),
            });
        }
        out
    }
}

#[derive(Clone)]
pub struct SlotStats {
    pub name: String,
    pub state: String,
    pub state6: String,
    pub active: i64,
    pub total: i64,
    pub failed: i64,
    pub bytes_in: i64,
    pub bytes_out: i64,
    pub rate_in: f64,
    pub rate_out: f64,
    pub weight: f64,
    pub present: bool,
    pub limit_mbps: f64,
}

/// Pausing by itself, ported from `autopause.go`.
pub struct AutoPauser {
    enabled: bool,
    manual_off: bool,
    held: bool,
    waiting: bool,
    low: Duration,
    high: Duration,
    quiet: Duration,
    last_tick: Option<Instant>,
    last_switch: Option<Instant>,
}

impl AutoPauser {
    pub fn new() -> Self {
        Self {
            enabled: false,
            manual_off: false,
            held: false,
            waiting: false,
            low: Duration::ZERO,
            high: Duration::ZERO,
            quiet: Duration::ZERO,
            last_tick: None,
            last_switch: None,
        }
    }

    pub fn start(&mut self, start_on: bool) {
        if !start_on {
            self.manual_off = true;
        } else if self.enabled {
            self.waiting = true;
        }
    }

    pub fn tick(&mut self, on: bool, usable: i64, active: i64) -> i32 {
        self.tick_at(Instant::now(), on, usable, active)
    }

    pub fn tick_at(&mut self, now: Instant, on: bool, usable: i64, active: i64) -> i32 {
        let mut dt = Duration::from_secs(1);
        if let Some(last) = self.last_tick {
            let d = now.saturating_duration_since(last);
            if !d.is_zero() && d < Duration::from_secs(2) {
                dt = d;
            }
        }
        self.last_tick = Some(now);
        if active == 0 {
            self.quiet += dt;
        } else {
            self.quiet = Duration::ZERO;
        }
        if !self.enabled {
            self.low = Duration::ZERO;
            self.high = Duration::ZERO;
            return 0;
        }
        if usable >= 2 {
            self.held = false;
        }
        let cooling = self
            .last_switch
            .is_some_and(|t| now.saturating_duration_since(t) < Duration::from_secs(30));
        if on && usable < 2 && !self.held {
            self.low += dt;
            self.high = Duration::ZERO;
            let settled =
                self.low >= Duration::from_secs(10) && self.quiet >= Duration::from_secs(10);
            if (settled || self.low >= Duration::from_secs(120)) && !cooling {
                self.low = Duration::ZERO;
                self.waiting = true;
                self.last_switch = Some(now);
                return 1;
            }
        } else if !on && self.waiting && !self.manual_off && usable >= 2 {
            self.high += dt;
            self.low = Duration::ZERO;
            if self.high >= Duration::from_secs(3) && !cooling {
                self.high = Duration::ZERO;
                self.waiting = false;
                self.last_switch = Some(now);
                return 2;
            }
        } else {
            self.low = Duration::ZERO;
            self.high = Duration::ZERO;
        }
        0
    }

    pub fn user_set(&mut self, on: bool, usable: i64) {
        self.low = Duration::ZERO;
        self.high = Duration::ZERO;
        self.waiting = false;
        self.manual_off = !on;
        self.held = on && usable < 2;
    }

    pub fn set_enabled(&mut self, enabled: bool, on: bool) {
        self.enabled = enabled;
        self.low = Duration::ZERO;
        self.high = Duration::ZERO;
        if enabled && !on && !self.manual_off {
            self.waiting = true;
        }
    }
}

/// `usable` and `moving` exactly as the Go tray computed them.
pub fn usable_and_moving(stats: &[SlotStats]) -> (i64, i64) {
    let mut usable = 0i64;
    let mut moving = 0i64;
    let mut rate = 0.0f64;
    for s in stats {
        if !s.present {
            continue;
        }
        if s.state == "up" || s.state6 == "up" {
            usable += 1;
        }
        moving += s.active;
        rate += s.rate_in + s.rate_out;
    }
    if rate < QUIET_RATE {
        moving = 0;
    }
    (usable, moving)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn nic(name: &str, v4: bool, v6: bool, weight: f64) -> Nic {
        Nic {
            name: name.to_string(),
            handle: 1,
            v4,
            v6,
            weight,
        }
    }

    fn slot(sched: &Scheduler, name: &str) -> Arc<Slot> {
        sched
            .inner
            .lock()
            .slots
            .iter()
            .find(|sl| sl.name == name)
            .cloned()
            .expect("slot")
    }

    #[test]
    fn removing_an_uncounted_udp_network_cancels_its_sessions() {
        let sched = Scheduler::new();
        sched.update(&[nic("wifi", true, false, 1.0)]);
        let old = slot(&sched, "wifi");
        let token = old.flow_token();
        assert_eq!(
            old.active.load(RELAXED),
            0,
            "DNS sockets do not hold a slot"
        );

        sched.update(&[]);
        sched.close_gone();

        assert!(
            token.is_cancelled(),
            "removed UDP sockets must be closed too"
        );
    }

    #[test]
    fn a_replaced_network_cancels_old_flows_and_ignores_its_probe_results() {
        let sched = Scheduler::new();
        sched.update(&[nic("wifi", true, false, 1.0)]);
        let old = slot(&sched, "wifi");
        let token = old.flow_token();
        sched.probe_due();
        let mut replacement = nic("wifi", true, false, 1.0);
        replacement.handle = 2;

        sched.update(&[replacement]);
        sched.set_state(&old, FAM4, true); // completion from the previous handle

        assert!(token.is_cancelled());
        assert_eq!(sched.snapshot()[0].state, "checking");
        assert_eq!(sched.probe_due().len(), 1, "new handle needs its own probe");
    }

    #[test]
    fn gaining_a_family_keeps_existing_flows_and_probe_state() {
        for (v4, v6, existing_fam, added_fam) in
            [(true, false, FAM4, FAM6), (false, true, FAM6, FAM4)]
        {
            let sched = Scheduler::new();
            sched.update(&[nic("wifi", v4, v6, 1.0)]);
            let old = sched
                .acquire_dest(existing_fam, &HashSet::new(), "app:42")
                .unwrap();
            let token = old.flow_token();
            sched.probe_due();
            sched.set_state(&old, existing_fam, true);
            sched.probe_finished(&old, existing_fam);

            sched.update(&[nic("wifi", true, true, 1.0)]);
            sched.close_gone();

            assert!(
                !token.is_cancelled(),
                "adding another family must keep the existing flow alive"
            );
            let current = slot(&sched, "wifi");
            assert!(Arc::ptr_eq(&old, &current));
            assert_eq!(current.active.load(RELAXED), 1);
            assert_eq!(current.g.lock().state[existing_fam].as_str(), "up");
            let due = sched.probe_due();
            assert_eq!(due.len(), 1, "only the added family needs a probe");
            assert_eq!(due[0].1, added_fam);
            let added = sched
                .acquire_dest(added_fam, &HashSet::new(), "app:43")
                .expect("the newly added family must accept flows");
            assert!(Arc::ptr_eq(&current, &added));
            sched.release_dest(&added, added_fam, "app:43");
            sched.release_dest(&old, existing_fam, "app:42");
            assert_eq!(current.active.load(RELAXED), 0);
        }
    }

    #[test]
    fn losing_a_family_cancels_the_old_slot_and_excludes_that_family() {
        for (v4, v6, lost_fam, kept_fam) in [(true, false, FAM6, FAM4), (false, true, FAM4, FAM6)] {
            let sched = Scheduler::new();
            sched.update(&[nic("wifi", true, true, 1.0)]);
            let old = sched
                .acquire_dest(lost_fam, &HashSet::new(), "app:42")
                .unwrap();
            let token = old.flow_token();
            sched.probe_due();

            sched.update(&[nic("wifi", v4, v6, 1.0)]);
            sched.close_gone();

            assert!(token.is_cancelled(), "lost-family flows must be closed");
            assert!(sched.acquire_dest(lost_fam, &HashSet::new(), "").is_none());
            let current = sched
                .acquire_dest(kept_fam, &HashSet::new(), "")
                .expect("the surviving family must accept new flows");
            assert!(!Arc::ptr_eq(&old, &current));
            assert!(!current.flow_token().is_cancelled());
            sched.set_state(&old, kept_fam, true);
            assert_eq!(current.g.lock().state[kept_fam].as_str(), "checking");
            sched.release_for(&current, kept_fam);
            sched.release_dest(&old, lost_fam, "app:42");
        }
    }

    #[test]
    fn non_finite_limits_do_not_panic_or_become_live_buckets() {
        let sched = Scheduler::new();
        sched.update(&[nic("wifi", true, false, 1.0)]);
        sched.set_limit("wifi", f64::INFINITY);
        assert_eq!(slot(&sched, "wifi").limit_mbps(), 0.0);
    }

    #[test]
    fn acquire_prefers_a_probed_up_network() {
        let sched = Scheduler::new();
        sched.update(&[nic("wifi", true, false, 1.0), nic("lte", true, false, 1.0)]);
        sched.set_state(&slot(&sched, "wifi"), FAM4, true);
        sched.set_state(&slot(&sched, "lte"), FAM4, false);

        let empty = HashSet::new();
        for _ in 0..10 {
            let picked = sched.acquire_dest(FAM4, &empty, "").expect("a slot");
            assert_eq!(picked.name, "wifi");
            sched.release_for(&picked, FAM4);
        }
        assert_eq!(slot(&sched, "wifi").active.load(RELAXED), 0);
    }

    #[test]
    fn an_apps_parallel_flows_spread_over_networks() {
        let sched = Scheduler::new();
        sched.update(&[nic("wifi", true, false, 1.0), nic("lte", true, false, 1.0)]);
        sched.set_state(&slot(&sched, "wifi"), FAM4, true);
        sched.set_state(&slot(&sched, "lte"), FAM4, true);

        let empty = HashSet::new();
        let first = sched.acquire_dest(FAM4, &empty, "app:42").expect("first");
        let second = sched.acquire_dest(FAM4, &empty, "app:42").expect("second");
        assert_ne!(first.name, second.name);
        sched.release_dest(&first, FAM4, "app:42");
        sched.release_dest(&second, FAM4, "app:42");
        assert_eq!(slot(&sched, "wifi").active.load(RELAXED), 0);
        assert_eq!(slot(&sched, "lte").active.load(RELAXED), 0);
    }

    #[test]
    fn v6_is_balanced_only_when_every_network_has_it() {
        let sched = Scheduler::new();
        sched.update(&[nic("wifi", true, true, 1.0), nic("lte", true, false, 1.0)]);
        sched.set_state(&slot(&sched, "wifi"), FAM4, true);
        sched.set_state(&slot(&sched, "lte"), FAM4, true);
        sched.set_state(&slot(&sched, "wifi"), FAM6, true);
        assert!(sched.v6_usable());
        assert!(!sched.v6_covers_all());

        // LTE gains IPv6: the update resets its family state, then a probe marks it up.
        sched.update(&[nic("wifi", true, true, 1.0), nic("lte", true, true, 1.0)]);
        sched.set_state(&slot(&sched, "lte"), FAM6, true);
        assert!(sched.v6_covers_all());
    }

    #[test]
    fn autopause_pauses_after_ten_quiet_seconds_and_resumes_after_the_gap() {
        let mut ap = AutoPauser::new();
        ap.set_enabled(true, true);
        let mut now = Instant::now();

        let mut action = 0;
        for _ in 0..12 {
            now += Duration::from_secs(1);
            action = ap.tick_at(now, true, 1, 0);
            if action != 0 {
                break;
            }
        }
        assert_eq!(action, 1, "one quiet network should pause");

        // Automatic switches are spaced by autoGap, so the resume waits.
        let mut action = 0;
        for _ in 0..35 {
            now += Duration::from_secs(1);
            action = ap.tick_at(now, false, 2, 0);
            if action != 0 {
                break;
            }
        }
        assert_eq!(action, 2, "a second network should resume after the gap");
    }

    #[test]
    fn a_user_start_with_one_network_does_not_auto_pause() {
        let mut ap = AutoPauser::new();
        ap.set_enabled(true, true);
        ap.user_set(true, 1);
        let mut now = Instant::now();
        for _ in 0..130 {
            now += Duration::from_secs(1);
            assert_eq!(ap.tick_at(now, true, 1, 0), 0);
        }
    }

    #[test]
    fn manual_off_is_never_resumed() {
        let mut ap = AutoPauser::new();
        ap.set_enabled(true, true);
        ap.user_set(false, 1);
        let mut now = Instant::now();
        for _ in 0..60 {
            now += Duration::from_secs(1);
            assert_eq!(ap.tick_at(now, false, 2, 0), 0);
        }
    }
}
