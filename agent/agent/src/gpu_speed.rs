//! How fast this laptop's GPU calculates (ADR 0087), for renters comparing laptops: the job runner multiplies matrices on it for a
//! little over a minute in the job image, and only the last part counts, so a laptop that slows down once it's hot shows the speed
//! it keeps.
//!
//! It's measured only while the laptop is plugged in, nobody is using it and no job runs, and given up the moment that changes:
//! the owner and a renter's job always come first, and half a measurement is never reported. It's part of every full self-test. The
//! first of those runs before the job image is on the laptop, so [`crate::care`] runs another once it is ([`due`]).

use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use serde::{Deserialize, Serialize};

use crate::host::Host;
use crate::self_test::Environment;

/// How often the laptop is looked at while the GPU works.
const LOOK_EVERY: Duration = Duration::from_millis(500);
/// Which laptop, app and method last measured, beside the agent's other state.
const MARKER: &str = "speed-measured";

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

/// One measurement.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Measured {
    /// The GPU, as `Hello` names it.
    pub gpu_uuid: String,
    /// Billions of 32-bit calculations a second.
    pub gflops: u32,
    /// The method's version.
    pub method: u32,
    /// How long the GPU worked, in seconds.
    pub seconds: u32,
}

impl Measured {
    /// As the protocol carries it.
    #[must_use]
    pub fn to_message(&self) -> agent_proto::v1::GpuSpeed {
        agent_proto::v1::GpuSpeed {
            gpu_uuid: self.gpu_uuid.clone(),
            gflops: self.gflops,
            method: self.method,
            seconds: self.seconds,
        }
    }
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
pub async fn measure(environment: &Environment) -> Result<Measured, String> {
    let (Some(quiet), Some(runner)) = (&environment.quiet, &environment.runner) else {
        return Err("only the running app measures it".to_owned());
    };
    let Some(image) = environment.cuda_image.as_ref().and_then(|name| name()) else {
        return Err("the job image isn't downloaded yet".to_owned());
    };
    let gpu_uuid = largest_gpu(environment).ok_or("no GPU can be read")?;
    quiet.quiet()?;
    quiet.measuring(true);
    let _told = Measuring(Arc::clone(quiet));
    let measuring = runner.measure_speed(image);
    tokio::pin!(measuring);
    let mut look = tokio::time::interval(LOOK_EVERY);
    loop {
        tokio::select! {
            measured = &mut measuring => {
                let speed = measured?;
                return Ok(Measured { gpu_uuid, gflops: speed.gflops, method: speed.method, seconds: speed.seconds });
            }
            _ = look.tick() => {
                if let Err(why) = quiet.quiet() {
                    runner.cancel_speed();
                    // It ends at once; waiting for that leaves nothing on the GPU.
                    let _ = (&mut measuring).await;
                    return Err(why.to_owned());
                }
            }
        }
    }
}

/// The GPU a job gets: the largest, the first by name among equals, as the control plane picks it.
fn largest_gpu(environment: &Environment) -> Option<String> {
    let mut gpus = environment.gpus.gpus().ok()?;
    gpus.sort_by(|a, b| b.vram_mb.cmp(&a.vram_mb).then_with(|| a.uuid.cmp(&b.uuid)));
    gpus.into_iter().next().map(|gpu| gpu.uuid)
}

/// What a measurement belongs to: another version of the app, of its Linux space or of the method measures again.
#[must_use]
pub fn stamp(distro_version: &str) -> String {
    format!("{} {distro_version} {}", crate::AGENT_VERSION, jobcore::protocol::SPEED_METHOD)
}

/// Whether this version hasn't measured this laptop yet.
#[must_use]
pub fn due(data_dir: &Path, stamp: &str) -> bool {
    std::fs::read_to_string(data_dir.join(MARKER)).map_or(true, |text| text.trim() != stamp)
}

/// Remembers that it has.
pub fn remember(data_dir: &Path, stamp: &str) {
    if let Err(error) = std::fs::write(data_dir.join(MARKER), format!("{stamp}\n")) {
        tracing::warn!(%error, "the speed measurement couldn't be remembered; it runs again");
    }
}
