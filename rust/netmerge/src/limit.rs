//! Per-network speed limits, ported from the Go engine's `limit.go`.
//!
//! Each network has two token buckets (one per direction) shared by every flow
//! and both address families. Caps are in Mbit/s everywhere, the unit the tray
//! shows.

use parking_lot::Mutex;
use std::time::{Duration, Instant};

pub const BYTES_PER_MBIT: f64 = 1_000_000.0 / 8.0;

const CHUNK_MIN: usize = 16 << 10;
const CHUNK_MAX: usize = 1 << 20;
const CHUNK_TIME: f64 = 0.005;

const BURST_MIN: f64 = 16.0 * 1024.0;
const BURST_TIME: f64 = 0.050;

/// Small datagrams skip the bucket so DNS, mDNS and calls stay responsive.
pub const UDP_FREE: usize = 512;

struct BucketState {
    rate: f64,
    burst: f64,
    tokens: f64,
    last: Instant,
}

struct Bucket {
    state: Mutex<BucketState>,
}

impl Bucket {
    fn new(bytes_per_sec: f64) -> Self {
        let burst = BURST_MIN.max(bytes_per_sec * BURST_TIME);
        Self {
            state: Mutex::new(BucketState {
                rate: bytes_per_sec,
                burst,
                tokens: burst,
                last: Instant::now(),
            }),
        }
    }

    /// Reserves `n` bytes and returns how long the caller must wait before
    /// they may pass. The reservation happens under the lock so concurrent
    /// flows queue fairly instead of all waking at once.
    fn take(&self, n: usize) -> Duration {
        let mut s = self.state.lock();
        let now = Instant::now();
        // Negative tokens are reservations already made by other flows. Keep
        // that debt so each concurrent caller queues behind previous callers.
        s.tokens =
            (s.tokens + now.saturating_duration_since(s.last).as_secs_f64() * s.rate).min(s.burst);
        s.last = now;
        s.tokens -= n as f64;
        if s.tokens < 0.0 {
            Duration::from_secs_f64(-s.tokens / s.rate)
        } else {
            Duration::ZERO
        }
    }
}

pub struct LimitPair {
    down: Bucket,
    up: Bucket,
    pub mbit: f64,
    pub chunk: usize,
}

impl LimitPair {
    pub fn new(mbit: f64) -> Self {
        let rate = (mbit.max(0.001)) * BYTES_PER_MBIT;
        let chunk = (rate * CHUNK_TIME) as usize;
        Self {
            down: Bucket::new(rate),
            up: Bucket::new(rate),
            mbit,
            chunk: chunk.clamp(CHUNK_MIN, CHUNK_MAX),
        }
    }

    /// Paces `n` bytes in one direction; `down` is traffic from the internet.
    pub fn take(&self, down: bool, n: usize) -> Duration {
        let bucket = if down { &self.down } else { &self.up };
        bucket.take(n)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_fresh_bucket_lets_the_first_chunk_through() {
        let pair = LimitPair::new(10.0);
        assert!(pair.take(true, pair.chunk).is_zero());
    }

    #[test]
    fn sustained_traffic_is_paced_at_the_cap() {
        let pair = LimitPair::new(10.0);
        let mut waited = Duration::ZERO;
        let mut seen_wait = false;
        for _ in 0..10 {
            let wait = pair.take(true, pair.chunk);
            waited += wait;
            seen_wait |= !wait.is_zero();
        }
        assert!(seen_wait, "draining the burst must start to wait");
        // 10 chunks at 10 Mbit/s is about 16 ms once the burst is used up.
        assert!(waited < Duration::from_secs(1));
    }

    #[test]
    fn a_second_flow_can_reserve_before_the_first_wait_ends() {
        // A low rate makes the first reservation land seconds in the future;
        // another flow asking now must not panic on the negative gap.
        let bucket = Bucket::new(1_000.0);
        let first = bucket.take(64 * 1024);
        let second = bucket.take(64 * 1024);
        assert!(first > Duration::ZERO);
        assert!(second >= first);
        assert!(
            second >= first + Duration::from_secs(65),
            "the second reservation must queue its 65.536 seconds after the first: {first:?}, {second:?}"
        );
    }

    #[test]
    fn reservations_longer_than_an_hour_still_obey_the_cap() {
        let bucket = Bucket::new(1_000.0);
        let wait = bucket.take(4_016_384); // 16 KiB burst plus 4,000 seconds
        assert!(wait >= Duration::from_secs(3_999));
    }

    #[test]
    fn directions_are_capped_independently() {
        let pair = LimitPair::new(10.0);
        assert!(pair.take(true, pair.chunk).is_zero());
        assert!(pair.take(false, pair.chunk).is_zero());
    }
}
