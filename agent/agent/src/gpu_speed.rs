//! How fast this laptop's GPU calculates, and how healthy it is (ADRs 0087, 0107): the job runner multiplies matrices on it for ten
//! minutes in the job image, long enough to get hot, while the agent watches its temperature, clocks, power and what slows it.
//! The first minute and the speed it keeps are both reported.
//!
//! It runs only while the laptop is taking jobs, is plugged in, nobody is using it and no job runs, and is given up the moment
//! that changes: the owner and a renter's job always come first. [`crate::care`] runs it when it is [`due`]: once the job image
//! is here, then monthly, after a new driver, app, Linux space or method, and when jobs ran slowed. Reaching the owner's
//! temperature limit ends it, and that is a result too.

use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use time::OffsetDateTime;

use crate::host::Host;
use crate::self_test::Environment;
use crate::telemetry::{GpuDetail, GpuSource, Slowdown};

/// How often the laptop is looked at while the GPU works.
const LOOK_EVERY: Duration = Duration::from_millis(500);
/// How often the GPU is looked at closely.
const SAMPLE_EVERY: Duration = Duration::from_secs(5);
/// The first and last stretches the figures are taken from, as the runner takes the speeds.
const FIRST: Duration = Duration::from_secs(60);
const LAST: Duration = Duration::from_secs(120);
/// A cause counts when it held for more than one look in this many of the last stretch.
const SHARE: usize = 4;
/// Measured again this long after, whatever else.
const AGAIN_AFTER: time::Duration = time::Duration::days(30);
/// Why a measurement ends when the GPU reaches the owner's limit, as [`Quiet::quiet`] says it.
pub const TOO_HOT: &str = "the GPU reached your temperature limit";
/// The last health report, beside the agent's other state.
const RECORD: &str = "gpu-health.json";

/// Whether the laptop is quiet enough to measure, and who is told that the GPU's use is ours.
pub trait Quiet: Send + Sync {
    /// Whether it is now, or why not, in words that follow "not measured:".
    ///
    /// # Errors
    /// Why not.
    fn quiet(&self) -> Result<(), &'static str>;
    /// A measurement starts or has ended.
    fn measuring(&self, on: bool);
}

impl Quiet for Host {
    fn quiet(&self) -> Result<(), &'static str> {
        Self::quiet(self)
    }

    fn measuring(&self, on: bool) {
        self.set_measuring(on);
    }
}

/// One health report.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Health {
    /// The GPU, as `Hello` names it.
    pub gpu_uuid: String,
    /// Billions of 32-bit calculations a second in the first minute.
    pub first_minute_gflops: u32,
    /// The same at the end: the speed it keeps. 0 when the measurement didn't get that far.
    pub steady_gflops: u32,
    /// The method's version.
    pub method: u32,
    /// How long the GPU worked, in seconds.
    pub seconds: u32,
    /// Its temperature before, and the highest during.
    pub start_temp_c: u32,
    /// The highest temperature seen.
    pub max_temp_c: u32,
    /// Its mean shader clock in the first minute and the last two, `MHz`.
    pub first_clock_mhz: u32,
    /// See [`Health::first_clock_mhz`].
    pub steady_clock_mhz: u32,
    /// Mean power in the last stretch, watts.
    pub power_w: Option<u32>,
    /// The power limit in force, and the maker's.
    pub power_limit_w: Option<u32>,
    /// See [`Health::power_limit_w`].
    pub default_power_limit_w: Option<u32>,
    /// What slowed it at the end.
    pub slowed_by: Vec<Slowdown>,
    /// The driver it ran with.
    pub driver_version: String,
}

impl Health {
    /// As the protocol carries it.
    #[must_use]
    pub fn to_message(&self) -> agent_proto::v1::GpuHealthReport {
        use agent_proto::v1::SlowdownCause;
        agent_proto::v1::GpuHealthReport {
            gpu_uuid: self.gpu_uuid.clone(),
            first_minute_gflops: self.first_minute_gflops,
            steady_gflops: self.steady_gflops,
            method: self.method,
            seconds: self.seconds,
            start_temp_c: signed(self.start_temp_c),
            max_temp_c: signed(self.max_temp_c),
            first_clock_mhz: signed(self.first_clock_mhz),
            steady_clock_mhz: signed(self.steady_clock_mhz),
            power_w: self.power_w.map(signed),
            power_limit_w: self.power_limit_w.map(signed),
            default_power_limit_w: self.default_power_limit_w.map(signed),
            slowed_by: self
                .slowed_by
                .iter()
                .map(|cause| match cause {
                    Slowdown::Heat => SlowdownCause::Heat,
                    Slowdown::PowerLimit => SlowdownCause::PowerLimit,
                    Slowdown::Battery => SlowdownCause::Battery,
                    Slowdown::OtherProgram => SlowdownCause::OtherProgram,
                } as i32)
                .collect(),
            driver_version: self.driver_version.clone(),
        }
    }
}

/// A small reading as the protocol carries it.
fn signed(value: u32) -> i32 {
    i32::try_from(value).unwrap_or(i32::MAX)
}

/// Tells the host whose work the GPU's use is, until it's dropped.
struct Measuring(Arc<dyn Quiet>);

impl Drop for Measuring {
    fn drop(&mut self) {
        self.0.measuring(false);
    }
}

/// Measures the GPU a job would get, or says why it can't be measured now.
///
/// # Errors
/// Why it wasn't measured.
pub async fn measure(environment: &Environment) -> Result<Health, String> {
    let (Some(quiet), Some(runner)) = (&environment.quiet, &environment.runner) else {
        return Err("only the running app measures it".to_owned());
    };
    let Some(image) = environment.cuda_image.as_ref().and_then(|name| name()) else {
        return Err("the job image isn't downloaded yet".to_owned());
    };
    let gpu = largest_gpu(environment.gpus.as_ref()).ok_or("no GPU can be read")?;
    quiet.quiet()?;
    let cold = environment.gpus.detail(&gpu.0);
    quiet.measuring(true);
    let _told = Measuring(Arc::clone(quiet));
    let measuring = runner.measure_speed(image);
    tokio::pin!(measuring);
    let mut look = tokio::time::interval(LOOK_EVERY);
    let started = Instant::now();
    let mut samples: Vec<(Duration, GpuDetail)> = Vec::new();
    let mut last_sample = Instant::now();
    loop {
        tokio::select! {
            measured = &mut measuring => {
                let speed = measured?;
                let mut health = summarise(&gpu, cold.as_ref(), &samples, started.elapsed());
                health.first_minute_gflops = speed.first_gflops;
                health.steady_gflops = speed.gflops;
                health.method = speed.method;
                health.seconds = speed.seconds;
                return Ok(health);
            }
            _ = look.tick() => {
                if last_sample.elapsed() >= SAMPLE_EVERY {
                    last_sample = Instant::now();
                    if let Some(detail) = environment.gpus.detail(&gpu.0) {
                        samples.push((started.elapsed(), detail));
                    }
                }
                if let Err(why) = quiet.quiet() {
                    runner.cancel_speed();
                    // It ends at once; waiting for that leaves nothing on the GPU.
                    let _ = (&mut measuring).await;
                    if why != TOO_HOT {
                        return Err(why.to_owned());
                    }
                    let mut health = summarise(&gpu, cold.as_ref(), &samples, started.elapsed());
                    health.method = jobcore::protocol::SPEED_METHOD;
                    health.seconds = u32::try_from(started.elapsed().as_secs()).unwrap_or(u32::MAX);
                    if !health.slowed_by.contains(&Slowdown::Heat) {
                        health.slowed_by.push(Slowdown::Heat);
                    }
                    return Ok(health);
                }
            }
        }
    }
}

/// What the samples of a measurement that ran for `ran` say; the speeds are the runner's to fill in.
fn summarise(
    (uuid, driver_version): &(String, String),
    cold: Option<&GpuDetail>,
    samples: &[(Duration, GpuDetail)],
    ran: Duration,
) -> Health {
    let first: Vec<&GpuDetail> = samples.iter().filter(|(at, _)| *at <= FIRST).map(|(_, detail)| detail).collect();
    let last: Vec<&GpuDetail> = samples.iter().filter(|(at, _)| *at + LAST >= ran).map(|(_, detail)| detail).collect();
    let mean = |values: Vec<u32>| {
        let count = u32::try_from(values.len()).unwrap_or(u32::MAX);
        values.into_iter().map(u64::from).sum::<u64>().checked_div(u64::from(count))
    };
    let clock = |stretch: &[&GpuDetail]| {
        mean(stretch.iter().map(|detail| detail.clock_mhz).filter(|clock| *clock > 0).collect())
            .and_then(|clock| u32::try_from(clock).ok())
            .unwrap_or(0)
    };
    let all = [Slowdown::Heat, Slowdown::PowerLimit, Slowdown::Battery, Slowdown::OtherProgram];
    let slowed_by = all
        .into_iter()
        .filter(|cause| last.iter().filter(|detail| detail.slowed.contains(cause)).count() * SHARE > last.len())
        .collect();
    let limits = samples.last().map(|(_, detail)| detail).or(cold);
    Health {
        gpu_uuid: uuid.clone(),
        first_minute_gflops: 0,
        steady_gflops: 0,
        method: 0,
        seconds: 0,
        start_temp_c: cold.map_or(0, |detail| detail.temp_c),
        max_temp_c: samples.iter().map(|(_, detail)| detail.temp_c).max().unwrap_or(0),
        first_clock_mhz: clock(&first),
        steady_clock_mhz: clock(&last),
        power_w: mean(last.iter().filter_map(|detail| detail.power_w).collect())
            .and_then(|watts| u32::try_from(watts).ok()),
        power_limit_w: limits.and_then(|detail| detail.power_limit_w),
        default_power_limit_w: limits.and_then(|detail| detail.default_power_limit_w),
        slowed_by,
        driver_version: driver_version.clone(),
    }
}

/// The GPU a job gets, with its driver: the largest, the first by name among equals, as the control plane picks it.
#[must_use]
pub fn largest_gpu(gpus: &dyn GpuSource) -> Option<(String, String)> {
    let mut gpus = gpus.gpus().ok()?;
    gpus.sort_by(|a, b| b.vram_mb.cmp(&a.vram_mb).then_with(|| a.uuid.cmp(&b.uuid)));
    gpus.into_iter().next().map(|gpu| (gpu.uuid, gpu.driver_version))
}

/// What a measurement belongs to: another version of the app, of its Linux space or of the method measures again.
#[must_use]
pub fn stamp(distro_version: &str) -> String {
    format!("{} {distro_version} {}", crate::AGENT_VERSION, jobcore::protocol::SPEED_METHOD)
}

/// The last measurement and what it belongs to.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Record {
    /// What it belongs to ([`stamp`]).
    pub stamp: String,
    /// When, seconds since 1970.
    pub at: i64,
    /// Jobs have run slowed since: measure again.
    #[serde(default)]
    pub again: bool,
    /// What it found.
    pub health: Health,
}

/// The last measurement kept on this laptop.
#[must_use]
pub fn last(data_dir: &Path) -> Option<Record> {
    serde_json::from_slice(&std::fs::read(data_dir.join(RECORD)).ok()?).ok()
}

/// Whether it's time to measure: never measured by this app and Linux space, a new driver, a month gone by, or jobs ran slowed.
#[must_use]
pub fn due(data_dir: &Path, stamp: &str, driver_version: &str, now: OffsetDateTime) -> bool {
    last(data_dir).is_none_or(|record| {
        record.again
            || record.stamp != stamp
            || record.health.driver_version != driver_version
            || now.unix_timestamp() - record.at >= AGAIN_AFTER.whole_seconds()
    })
}

/// Keeps a measurement.
pub fn remember(data_dir: &Path, stamp: &str, health: &Health, now: OffsetDateTime) {
    write(
        data_dir,
        &Record { stamp: stamp.to_owned(), at: now.unix_timestamp(), again: false, health: health.clone() },
    );
}

/// Jobs ran slowed: the next quiet time measures again.
pub fn measure_again(data_dir: &Path) {
    if let Some(mut record) = last(data_dir).filter(|record| !record.again) {
        record.again = true;
        write(data_dir, &record);
    }
}

fn write(data_dir: &Path, record: &Record) {
    let written = serde_json::to_vec(record)
        .map_err(std::io::Error::other)
        .and_then(|text| std::fs::write(data_dir.join(RECORD), text));
    if let Err(error) = written {
        tracing::warn!(%error, "the GPU's health couldn't be remembered; it is measured again");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn looked(temp_c: u32, clock_mhz: u32, slowed: &[Slowdown]) -> GpuDetail {
        GpuDetail {
            temp_c,
            clock_mhz,
            power_w: Some(90),
            power_limit_w: Some(95),
            default_power_limit_w: Some(115),
            slowed: slowed.to_vec(),
        }
    }

    #[test]
    fn a_measurement_keeps_the_cold_start_and_what_held_at_the_end() {
        let gpu = ("GPU-1".to_owned(), "566.36".to_owned());
        let samples: Vec<(Duration, GpuDetail)> = (1..=120)
            .map(|n| {
                let at = Duration::from_secs(n * 5);
                let hot = at > Duration::from_secs(300);
                (
                    at,
                    looked(
                        if hot { 86 } else { 70 },
                        if hot { 1500 } else { 1900 },
                        if hot { &[Slowdown::Heat] } else { &[] },
                    ),
                )
            })
            .collect();
        let health = summarise(&gpu, Some(&looked(45, 300, &[])), &samples, Duration::from_secs(600));
        assert_eq!((health.start_temp_c, health.max_temp_c), (45, 86));
        assert_eq!((health.first_clock_mhz, health.steady_clock_mhz), (1900, 1500));
        assert_eq!(health.slowed_by, [Slowdown::Heat]);
        assert_eq!(
            (health.power_w, health.power_limit_w, health.default_power_limit_w),
            (Some(90), Some(95), Some(115))
        );
    }

    #[test]
    fn measured_again_monthly_after_a_new_driver_and_when_jobs_ran_slowed() {
        let dir = tempfile::tempdir().unwrap();
        let now = OffsetDateTime::from_unix_timestamp(1_800_000_000).unwrap();
        assert!(due(dir.path(), "a", "566.36", now), "never measured");
        let mut health = summarise(&("GPU-1".to_owned(), "566.36".to_owned()), None, &[], Duration::ZERO);
        health.steady_gflops = 9000;
        remember(dir.path(), "a", &health, now);
        assert!(!due(dir.path(), "a", "566.36", now + time::Duration::days(29)));
        assert!(due(dir.path(), "a", "566.36", now + time::Duration::days(30)));
        assert!(due(dir.path(), "b", "566.36", now), "another app or Linux space");
        assert!(due(dir.path(), "a", "580.00", now), "another driver");
        measure_again(dir.path());
        assert!(due(dir.path(), "a", "566.36", now), "jobs ran slowed");
    }
}
