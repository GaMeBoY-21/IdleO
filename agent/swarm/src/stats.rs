//! What the streams saw, added up without a lock on the hot path, and how long answers took.

use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::time::Duration;

use serde::Serialize;

/// Upper bounds of the latency buckets, in milliseconds; the last is everything slower. A load test calls a figure worse
/// when it is more than 15% up (scripts/load/report.py), so no two bounds that such a figure falls between are further
/// apart than that: with a step of twice, the same answers either side of a bound read as twice as slow.
const BUCKETS: usize = 104;
const BOUNDS_MS: [u64; BUCKETS] = bounds();

/// 5 ms, then each a tenth above the last, to a little over a minute; then everything slower.
const fn bounds() -> [u64; BUCKETS] {
    let mut bounds = [u64::MAX; BUCKETS];
    let mut bound = 5;
    let mut i = 0;
    while i < BUCKETS - 1 {
        bounds[i] = bound;
        bound += if bound < 10 { 1 } else { bound / 10 };
        i += 1;
    }
    bounds
}

/// A histogram of how long something took.
#[derive(Debug)]
pub struct Latency([AtomicU64; BUCKETS]);

impl Default for Latency {
    fn default() -> Self {
        Self(std::array::from_fn(|_| AtomicU64::new(0)))
    }
}

impl Latency {
    /// One more, which took `took`.
    pub fn record(&self, took: Duration) {
        let ms = u64::try_from(took.as_millis()).unwrap_or(u64::MAX);
        let bucket = BOUNDS_MS.iter().position(|bound| ms <= *bound).unwrap_or(BOUNDS_MS.len() - 1);
        self.0[bucket].fetch_add(1, Ordering::Relaxed);
    }

    /// The bucket bound `share` of them were within, in milliseconds; none when there are none.
    pub fn within(&self, share: f64) -> Option<u64> {
        let counts: Vec<u64> = self.0.iter().map(|count| count.load(Ordering::Relaxed)).collect();
        let total: u64 = counts.iter().sum();
        #[allow(clippy::cast_precision_loss, clippy::cast_possible_truncation, clippy::cast_sign_loss)]
        let wanted = (total as f64 * share).ceil() as u64;
        let mut seen = 0;
        (total > 0).then(|| {
            for (bound, count) in BOUNDS_MS.iter().zip(&counts) {
                seen += count;
                if seen >= wanted {
                    return *bound;
                }
            }
            u64::MAX
        })
    }
}

/// Everything counted.
#[derive(Debug, Default)]
pub struct Stats {
    /// Streams open and welcomed now.
    pub connected: AtomicI64,
    /// The most there have been at once.
    pub most_connected: AtomicI64,
    /// Streams that ended before they were asked to.
    pub lost: AtomicU64,
    /// Attempts to open a stream that failed.
    pub refused: AtomicU64,
    /// Heartbeats sent.
    pub heartbeats: AtomicU64,
    /// Offers accepted.
    pub offers: AtomicU64,
    /// Sessions running now.
    pub running: AtomicI64,
    /// Usage reports sent.
    pub usage: AtomicU64,
    /// Messages that need an ack and haven't had one.
    pub unacked: AtomicI64,
    /// From dialling to Welcome.
    pub welcome: Latency,
    /// From sending a message to its ack.
    pub ack: Latency,
}

/// One line of the output.
#[derive(Debug, Serialize)]
pub struct Line {
    seconds: u64,
    connected: i64,
    most_connected: i64,
    lost: u64,
    refused: u64,
    heartbeats: u64,
    offers: u64,
    running: i64,
    usage: u64,
    unacked: i64,
    welcome_p95_ms: Option<u64>,
    ack_p95_ms: Option<u64>,
    ack_p99_ms: Option<u64>,
}

impl Stats {
    /// Another stream is open.
    pub fn opened(&self) {
        let now = self.connected.fetch_add(1, Ordering::Relaxed) + 1;
        self.most_connected.fetch_max(now, Ordering::Relaxed);
    }

    /// Where it stands, `after` the start.
    pub fn line(&self, after: Duration) -> Line {
        Line {
            seconds: after.as_secs(),
            connected: self.connected.load(Ordering::Relaxed),
            most_connected: self.most_connected.load(Ordering::Relaxed),
            lost: self.lost.load(Ordering::Relaxed),
            refused: self.refused.load(Ordering::Relaxed),
            heartbeats: self.heartbeats.load(Ordering::Relaxed),
            offers: self.offers.load(Ordering::Relaxed),
            running: self.running.load(Ordering::Relaxed),
            usage: self.usage.load(Ordering::Relaxed),
            unacked: self.unacked.load(Ordering::Relaxed),
            welcome_p95_ms: self.welcome.within(0.95),
            ack_p95_ms: self.ack.within(0.95),
            ack_p99_ms: self.ack.within(0.99),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_share_of_the_answers_is_within_its_bucket() {
        let latency = Latency::default();
        assert_eq!(latency.within(0.95), None);
        for ms in 1..=100 {
            latency.record(Duration::from_millis(ms));
        }
        for (share, exact) in [(0.5, 50), (0.95, 95)] {
            let within = latency.within(share).unwrap();
            assert!(within >= exact && within <= exact + exact / 10, "{share}: {within}");
        }
        latency.record(Duration::from_secs(600));
        assert_eq!(latency.within(1.0), Some(u64::MAX));
    }
}
