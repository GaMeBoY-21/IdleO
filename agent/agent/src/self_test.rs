//! The self-test (ADR 0033): one implementation, run by the setup app (`idleo-agent self-test --json`), by an
//! update's trial (`--quick`), and by the running agent after enrolment, after each update and when its tray asks, whose
//! report goes to the control plane as `SelfTestReport`.
//!
//! Named checks, each with whether it passed, what it found and how long it took:
//!
//! 1. `distro_registered`: our distribution is registered, as WSL 2.
//! 2. `lockdown_config`: its `/etc/wsl.conf` is `agent/distro/wsl.conf`, byte for byte.
//!    `other_linux_apps` (ADR 0081): how many other distributions share Windows' Linux kernel with ours. Never a failure: their
//!    owner is told, in setup and in the window.
//! 3. `gpu_visible`: `nvidia-smi` inside it lists the GPU NVML sees on Windows.
//! 4. `container_runtime`: containerd answers.
//! 5. `runner`: the job runner (ADR 0035) answers, the sandbox's network rules are loaded, a scratch disk can be made and
//!    removed, and nothing is left behind by sessions that have finished (`leftovers`: no container, process, mount, loop
//!    device, scratch file or session network that no running session holds).
//!    `scratch_encryption` (ADR 0038): this machine's Linux kernel can encrypt a scratch disk: a small encrypted volume is
//!    made with a key of its own, written, read, closed and erased, and its image never held what was written in the clear.
//!    A laptop that can't is not listed: the runner refuses its jobs (`sandbox_not_ready`), so a renter's files are never on a
//!    plain disk. A development distribution that can't only says so (skipped), and makes plain disks.
//!    `kernel_current` (ADR 0081): that kernel has the fixes it must have (`agent/distro/wsl-kernel.json`).
//! 6. `gpu_in_container`: the runner starts the GPU-check image as it starts a job: it prints the GPU's name and memory, and has
//!    no device but the GPU; and, once the
//!    job image is on the laptop, a real CUDA calculation (a matrix multiply through `PyTorch`, checked against the CPU's
//!    answer) runs in it; before it's downloaded that part is "skipped: image not downloaded yet", not a failure.
//! 7. `lockdown`: `verify-lockdown.sh` passes inside the distribution.
//! 8. `network_lockdown`: in a throwaway container on a session network, the gateway, an address in each private range
//!    and a link-local address are unreachable, and a public HTTPS address is reachable (when the laptop is online). This
//!    is the real check that a renter's job can't reach the owner's home network.
//!    `gpu_scrub` (ADR 0081): the GPU's memory can be cleared, as it is between sessions; without that no job runs.
//! 9. `windows_current`, `gpu_driver_current` (ADR 0092): Windows and the NVIDIA driver have the security fixes they must have
//!    ([`crate::minimums`]); without them no job runs.
//! 10. `disk`: free space where the distribution's disk lives.
//! 11. `storage_speed`: 32 MB up to our storage and back, only in the running agent once linked.
//!
//! 12. `gpu_speed`: what the last health measurement found ([`crate::gpu_speed`]), only in the running agent. Never a failure.
//!
//! Beside the checks, a development build's setup can ask for environment facts (`--facts`, [`crate::facts`]); they never
//! change whether the test passed.
//!
//! `--quick` skips the slow ones (`gpu_in_container`, `lockdown`, `network_lockdown`, `gpu_scrub`, `storage_speed`, `gpu_speed`), and
//! `windows_current` and `gpu_driver_current`: it is an update's trial, and an old driver is no reason to undo a new app. On Linux and macOS, and with fake
//! GPUs, every check is skipped and the test passes, so the local stack is unchanged.

use std::future::Future;
use std::path::PathBuf;
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, Instant};

use idleo_release::wsl::{Runner, Wsl};
use serde::{Deserialize, Serialize};

use crate::telemetry::GpuSource;

pub use jobcore::protocol::MACHINE_OFFLINE;

/// Whether the report found the distribution offline: `network_lockdown` skipped the internet because the distribution
/// couldn't reach it. Setup, which has just reached IdleO from Windows, takes that as Linux being cut off (a VPN, most often).
#[must_use]
pub fn distribution_offline(report: &Report) -> bool {
    report.checks.iter().any(|check| check.name == "network_lockdown" && check.detail.contains(MACHINE_OFFLINE))
}

/// The lockdown the distribution must carry: the repository's own file.
pub const WSL_CONF: &str = include_str!("../../distro/wsl.conf");
/// The least free disk, in GB, for a host to pass: room for the default 20 GB the owner keeps and a job's files.
pub const MIN_FREE_GB: u64 = 30;
/// The size of the speed check's object.
pub const SPEED_TEST_BYTES: usize = 32 * 1024 * 1024;

/// One check.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Check {
    /// Its name, for example `gpu_visible`.
    pub name: String,
    /// Whether it passed.
    pub passed: bool,
    /// What it found, in one line: never a path or a user name.
    pub detail: String,
    /// How long it took, in milliseconds.
    pub took_ms: u64,
}

impl Check {
    /// As the protocol carries it.
    #[must_use]
    pub fn to_message(&self) -> agent_proto::v1::SelfTestCheck {
        agent_proto::v1::SelfTestCheck {
            name: self.name.clone(),
            passed: self.passed,
            detail: self.detail.clone(),
            took: prost_types::Duration::try_from(Duration::from_millis(self.took_ms)).ok(),
        }
    }
}

/// Told of each check as it ends, so a requested self-test shows them one by one.
pub type CheckSink<'a> = dyn Fn(&Check) + Send + Sync + 'a;

/// The checks so far, each passed to the sink as it is added.
struct Collected<'a> {
    list: Vec<Check>,
    sink: Option<&'a CheckSink<'a>>,
}

impl<'a> Collected<'a> {
    fn new(sink: Option<&'a CheckSink<'a>>) -> Self {
        Self { list: Vec::new(), sink }
    }

    fn push(&mut self, check: Check) {
        if let Some(sink) = self.sink {
            sink(&check);
        }
        self.list.push(check);
    }
}

/// A self-test's results, also `self-test --json`'s output.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Report {
    /// Every check that ran, in order.
    pub checks: Vec<Check>,
    /// True if every check passed.
    pub passed: bool,
    /// The distribution's version; empty without one.
    pub distro_version: String,
    /// Environment facts, only when asked for in a development build (`self-test --facts`, [`crate::facts`]). They
    /// are never checks: nothing in them can fail the test, and they aren't sent to the control plane.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub facts: Vec<crate::facts::Fact>,
    /// What the speed check measured this laptop's upload to be, in kbit/s, when it ran (ADR 0038).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub upload_kbps: Option<u32>,
    /// What jobs may use of it: half, never under the config's floor, in kbit/s; present with `upload_kbps`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub upload_cap_kbps: Option<u32>,
    /// What the speed check measured this laptop's download from our storage to be, in kbit/s, when it ran.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub download_kbps: Option<u32>,
    /// The owner's other Linux apps (ADR 0081): for setup and the window only. The control plane is told how many, never which.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub other_linux: Option<Vec<String>>,
}

impl Report {
    /// As the protocol carries it.
    #[must_use]
    pub fn to_message(&self) -> agent_proto::v1::SelfTestReport {
        self.to_message_for("")
    }

    /// As the protocol carries it, answering the requested run `run_id` (empty for a self-test the agent ran on its own).
    #[must_use]
    pub fn to_message_for(&self, run_id: &str) -> agent_proto::v1::SelfTestReport {
        agent_proto::v1::SelfTestReport {
            checks: self.checks.iter().map(Check::to_message).collect(),
            passed: self.passed,
            distro_version: self.distro_version.clone(),
            upload_kbps: self.upload_kbps.unwrap_or(0),
            upload_cap_kbps: self.upload_cap_kbps.unwrap_or(0),
            download_kbps: self.download_kbps.unwrap_or(0),
            run_id: run_id.to_owned(),
            other_linux_apps: self.other_linux.as_ref().map(|names| u32::try_from(names.len()).unwrap_or(u32::MAX)),
            // Measured apart from the self-test since ADR 0107, and sent as a health report.
            gpu_speed: None,
        }
    }
}

/// What the storage speed check found.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Speed {
    /// The detail line for the self-test: "up 48 Mbit/s, down 96 Mbit/s".
    pub detail: String,
    /// How fast it uploaded, in kbit/s: what jobs' upload is capped by (ADR 0038).
    pub up_kbps: u32,
    /// How fast it downloaded, in kbit/s: the host score's bandwidth is made of both directions.
    pub down_kbps: u32,
}

/// The storage speed check: the running agent asks the control plane for a grant over its stream, writes and reads
/// one object, and says how fast. Returns what it found, or why it failed.
pub trait SpeedCheck: Send + Sync {
    /// Runs the check.
    fn measure(&self) -> Pin<Box<dyn Future<Output = Result<Speed, String>> + Send + '_>>;
}

/// What the self-test asks the job runner (ADR 0035): its own answer, and its checks.
pub trait RunnerChecks: Send + Sync {
    /// The runner's `hello`.
    fn hello(&self) -> Pin<Box<dyn Future<Output = Result<jobcore::protocol::HelloAnswer, String>> + Send + '_>>;
    /// The runner's checks (`quick` leaves out the container and the CUDA calculation), with the job image to run the CUDA
    /// calculation in, if it has been downloaded.
    fn checks(
        &self,
        cuda_image: Option<String>,
        quick: bool,
    ) -> Pin<Box<dyn Future<Output = Result<Vec<jobcore::protocol::Check>, String>> + Send + '_>>;
    /// How fast the GPU calculates in `image`, over a minute or more ([`crate::gpu_speed`]).
    fn measure_speed(
        &self,
        _image: String,
    ) -> Pin<Box<dyn Future<Output = Result<jobcore::protocol::GpuSpeed, String>> + Send + '_>> {
        Box::pin(async { Err("the job runner can't measure it".to_owned()) })
    }
    /// Ends a measurement under way.
    fn cancel_speed(&self) {}
}

impl RunnerChecks for crate::runner::container::ContainerRunner {
    fn hello(&self) -> Pin<Box<dyn Future<Output = Result<jobcore::protocol::HelloAnswer, String>> + Send + '_>> {
        Box::pin(async move { Self::hello(self).await.map_err(|failure| failure.message) })
    }

    fn checks(
        &self,
        cuda_image: Option<String>,
        quick: bool,
    ) -> Pin<Box<dyn Future<Output = Result<Vec<jobcore::protocol::Check>, String>> + Send + '_>> {
        Box::pin(async move { self.self_check(cuda_image, quick).await.map_err(|failure| failure.message) })
    }

    fn measure_speed(
        &self,
        image: String,
    ) -> Pin<Box<dyn Future<Output = Result<jobcore::protocol::GpuSpeed, String>> + Send + '_>> {
        Box::pin(async move { Self::measure_speed(self, image).await.map_err(|failure| failure.message) })
    }

    fn cancel_speed(&self) {
        Self::cancel_speed(self);
    }
}

/// Names the job image to run the CUDA calculation in, if there is one.
pub type CudaImage = Arc<dyn Fn() -> Option<String> + Send + Sync>;

/// What the self-test looks at.
pub struct Environment {
    /// What runs `wsl.exe`.
    pub wsl: Arc<dyn Runner>,
    /// Our distribution's version, if one is installed; `None` on Linux and macOS.
    pub distro_version: Option<String>,
    /// The GPUs, through NVML.
    pub gpus: Arc<dyn GpuSource>,
    /// Where the distribution's disk lives, for the free-space check.
    pub disk_dir: PathBuf,
    /// Free bytes on a folder's volume.
    pub free_bytes: fn(&std::path::Path) -> std::io::Result<u64>,
    /// Skip everything: Linux, macOS and fake GPUs.
    pub skip: Option<String>,
    /// The job runner, for the `runner` and `network_lockdown` checks and the CUDA calculation.
    pub runner: Option<Arc<dyn RunnerChecks>>,
    /// Names the job image to run the CUDA calculation in, asked each time (the agent learns its images from the control
    /// plane's Welcome); `None`, or an answer of none, until the image has been downloaded.
    pub cuda_image: Option<CudaImage>,
    /// The least upload, in kbit/s, a job may use whatever the line measures (`min_upload_kbps` in `agent.toml`).
    pub min_upload_kbps: u32,
    /// The minimums Windows and the driver are held to; `None` only where every check is skipped.
    pub minimums: Option<Arc<crate::minimums::Guard>>,
    /// Whether the laptop is quiet enough to measure its GPU's speed; `None` where it's never measured (setup's own self-test).
    pub quiet: Option<Arc<dyn crate::gpu_speed::Quiet>>,
    /// The last health measurement, for the self-test to say; `None` where there's none to read.
    pub speed_measured: Option<LastSpeed>,
    /// The control plane's clock less this laptop's, in seconds, asked each time; `None` where nothing tells.
    pub clock_offset: Option<ClockOffset>,
}

/// The control plane's clock less this laptop's, in seconds, once it has been heard from.
pub type ClockOffset = Arc<dyn Fn() -> Option<i64> + Send + Sync>;

/// How far the clock may be out: past this, what's signed for a time and what's billed by it go wrong.
const CLOCK_WITHIN_SECS: i64 = 120;

/// The last health measurement, asked each time.
pub type LastSpeed = Arc<dyn Fn() -> Option<crate::gpu_speed::Health> + Send + Sync>;

/// Runs the self-test. `quick` leaves out the slow checks; `speed` is the storage speed check, only in the running,
/// linked agent.
pub async fn run(environment: &Environment, quick: bool, speed: Option<&dyn SpeedCheck>) -> Report {
    run_with(environment, quick, speed, None).await
}

#[allow(clippy::too_many_lines)] // The checks in the order they run, each with its own words: clearer whole than split.
/// [`run`], telling `sink` of each check as it ends.
pub async fn run_with(
    environment: &Environment,
    quick: bool,
    speed: Option<&dyn SpeedCheck>,
    sink: Option<&CheckSink<'_>>,
) -> Report {
    if let Some(why) = &environment.skip {
        let checks = names(quick, speed.is_some())
            .into_iter()
            .map(|name| Check { name: name.to_owned(), passed: true, detail: format!("skipped: {why}"), took_ms: 0 })
            .collect::<Vec<_>>();
        if let Some(sink) = sink {
            checks.iter().for_each(sink);
        }
        return finish(checks, String::new(), (None, None), 0);
    }
    let mut checks = Collected::new(sink);
    let Some(version) = environment.distro_version.clone() else {
        checks.push(Check {
            name: "distro_registered".to_owned(),
            passed: false,
            detail: "no IdleO distribution is installed".to_owned(),
            took_ms: 0,
        });
        return finish(checks.list, String::new(), (None, None), 0);
    };
    let name = idleo_release::manifest::distro_name(&version);
    let wsl = Wsl::new(Arc::clone(&environment.wsl));

    checks.push(timed("distro_registered", || match wsl.wsl_version_of(&name) {
        Ok(Some(2)) => (true, format!("{name}, WSL 2")),
        Ok(Some(v)) => (false, format!("{name} is WSL {v}, not 2")),
        Ok(None) => (false, format!("{name} isn't registered")),
        Err(e) => (false, e.to_string()),
    }));
    if !checks.list[0].passed {
        return finish(checks.list, version, (None, None), 0);
    }
    checks.push(timed("lockdown_config", || match wsl.exec(&name, "cat", &["/etc/wsl.conf"]) {
        Ok(output) if output.ok() && output.stdout == WSL_CONF => (true, "matches agent/distro/wsl.conf".to_owned()),
        Ok(output) if output.ok() => (false, "differs from agent/distro/wsl.conf".to_owned()),
        Ok(output) => (false, first_line(&output.text())),
        Err(e) => (false, e.to_string()),
    }));
    let others = wsl.others();
    checks.push(timed("other_linux_apps", || match &others {
        Ok(names) if names.is_empty() => (true, "no other Linux apps are installed".to_owned()),
        Ok(names) => {
            (true, format!("{} installed beside IdleO: they share Windows' Linux kernel with it", names.len()))
        }
        Err(e) => (false, e.to_string()),
    }));
    let gpu = environment.gpus.gpus().ok().and_then(|gpus| gpus.into_iter().next()).map(|gpu| gpu.name);
    checks.push(timed("gpu_visible", || {
        let Some(gpu) = &gpu else { return (false, "NVML found no GPU on Windows".to_owned()) };
        match wsl.exec(&name, "nvidia-smi", &["--query-gpu=name", "--format=csv,noheader"]) {
            Ok(output) if output.ok() && output.stdout.lines().any(|line| line.trim() == gpu.trim()) => {
                (true, format!("{} inside the distribution", gpu.trim()))
            }
            Ok(output) if output.ok() => (false, format!("nvidia-smi lists {:?}, not {gpu}", output.stdout.trim())),
            Ok(output) => (false, first_line(&output.text())),
            Err(e) => (false, e.to_string()),
        }
    }));
    checks.push(timed("container_runtime", || match wsl.exec(&name, "ctr", &["version"]) {
        Ok(output) if output.ok() => (true, "containerd answers".to_owned()),
        Ok(output) => (false, first_line(&output.text())),
        Err(e) => (false, e.to_string()),
    }));
    // The job runner answers for itself and runs its own checks (ADR 0035), once; what they found is read below.
    let runner_started = Instant::now();
    let (hello, results) = match &environment.runner {
        Some(runner) => {
            let hello = runner.hello().await;
            let results = if hello.is_ok() {
                runner.checks(environment.cuda_image.as_ref().and_then(|name| name()), quick).await
            } else {
                Err(String::new())
            };
            (Some(hello), Some(results))
        }
        None => (None, None),
    };
    let found = |name: &str| -> Option<&jobcore::protocol::Check> {
        results
            .as_ref()
            .and_then(|results| results.as_ref().ok())
            .and_then(|list| list.iter().find(|check| check.name == name))
    };
    let (runner_passed, runner_detail) = match (&hello, &results) {
        (None, _) => (false, "no job runner is set up on this machine".to_owned()),
        (Some(Err(why)), _) => (false, format!("the job runner doesn't answer: {why}")),
        (Some(Ok(answer)), _) if !answer.rules_loaded => {
            (false, "the job runner answers, but the sandbox's network rules aren't loaded".to_owned())
        }
        (Some(Ok(answer)), Some(Err(why))) => {
            (false, format!("the job runner {} couldn't run its checks: {why}", answer.runner_version))
        }
        (Some(Ok(answer)), _) => {
            let failed: Vec<String> = ["sandbox_rules", "scratch_disk", "leftovers", "abuse_blocklist"]
                .iter()
                .filter_map(|name| found(name).filter(|check| check.status != jobcore::protocol::CheckStatus::Passed))
                .map(|check| format!("{}: {}", check.name, check.detail))
                .collect();
            if failed.is_empty() {
                (
                    true,
                    format!(
                        "answers (version {}), the sandbox's rules are loaded, a scratch disk can be made and removed, nothing is left from finished sessions, an abuse blocklist is loaded",
                        answer.runner_version
                    ),
                )
            } else {
                (false, failed.join("; "))
            }
        }
    };
    checks.push(Check {
        name: "runner".to_owned(),
        passed: runner_passed,
        detail: cut(&runner_detail),
        took_ms: millis(runner_started),
    });
    // The checks that are the runner's own, as it answered them: one it skipped passes and says why.
    let answered = |name: &str| {
        timed(name, || match found(name) {
            Some(check) if check.status == jobcore::protocol::CheckStatus::Failed => (false, check.detail.clone()),
            Some(check) if check.status == jobcore::protocol::CheckStatus::Skipped => {
                (true, format!("skipped: {}", check.detail))
            }
            Some(check) => (true, check.detail.clone()),
            None => (false, "the job runner didn't run it".to_owned()),
        })
    };
    if results.as_ref().is_some_and(Result::is_ok) {
        checks.push(answered("scratch_encryption"));
        checks.push(answered("kernel_current"));
    }
    if !quick {
        checks.push(timed("gpu_in_container", || {
            // The runner starts it as it starts a job, so what is checked is what a job gets: the GPU and no other device.
            let smi = match found("gpu_devices") {
                Some(check) if check.status != jobcore::protocol::CheckStatus::Passed => Err(check.detail.clone()),
                Some(check) if gpu.as_ref().is_some_and(|gpu| check.detail.contains(gpu.trim())) => {
                    Ok(check.detail.clone())
                }
                Some(check) => Err(format!("the container saw another GPU: {}", check.detail)),
                None => Err("the job runner didn't run it".to_owned()),
            };
            // Then the real calculation, in the job image, once it's here: skipped (not failed) before.
            match (smi, found("cuda_matmul")) {
                (Err(why), _) => (false, why),
                (Ok(smi), Some(cuda)) if cuda.status == jobcore::protocol::CheckStatus::Failed => {
                    (false, format!("{smi}; the CUDA calculation failed: {}", cuda.detail))
                }
                (Ok(smi), Some(cuda)) if cuda.status == jobcore::protocol::CheckStatus::Skipped => {
                    (true, format!("{smi}; CUDA calculation skipped: {}", cuda.detail))
                }
                (Ok(smi), Some(cuda)) => (true, format!("{smi}; {}", cuda.detail)),
                (Ok(smi), None) => (true, format!("{smi}; CUDA calculation skipped: no job runner answered")),
            }
        }));
        checks.push(timed("lockdown", || match wsl.exec(&name, "/usr/local/share/idleo/verify-lockdown.sh", &[]) {
            Ok(output) if output.ok() => (true, "verify-lockdown.sh passed".to_owned()),
            Ok(output) => (false, last_line(&output.text())),
            Err(e) => (false, e.to_string()),
        }));
        checks.push(answered("network_lockdown"));
        checks.push(answered("gpu_scrub"));
        if let Some(minimums) = &environment.minimums {
            let started = Instant::now();
            let found = minimums.look();
            for (name, (standing, detail)) in
                [("windows_current", &found.windows), ("gpu_driver_current", &found.driver)]
            {
                checks.push(Check {
                    name: name.to_owned(),
                    passed: standing.is_current(),
                    detail: cut(detail),
                    took_ms: millis(started),
                });
            }
        }
    }
    checks.push(timed("clock", || match environment.clock_offset.as_ref().and_then(|offset| offset()) {
        Some(offset) if offset.abs() > CLOCK_WITHIN_SECS => {
            (false, format!("this laptop's clock is {} minutes out", (offset.abs() + 30) / 60))
        }
        Some(_) => (true, "the clock is right".to_owned()),
        None => (true, "skipped: IdleO hasn't been heard from".to_owned()),
    }));
    checks.push(timed("disk", || match (environment.free_bytes)(&environment.disk_dir) {
        Ok(bytes) => {
            let gb = bytes / 1_000_000_000;
            (gb >= MIN_FREE_GB, format!("{gb} GB free (at least {MIN_FREE_GB} GB needed)"))
        }
        Err(e) => (false, format!("free space couldn't be read: {e}")),
    }));
    let mut upload_kbps = None;
    let mut download_kbps = None;
    if !quick && let Some(speed) = speed {
        let started = Instant::now();
        let (passed, detail) = match speed.measure().await {
            Ok(found) => {
                upload_kbps = Some(found.up_kbps);
                download_kbps = Some(found.down_kbps);
                (true, found.detail)
            }
            Err(e) => (false, e),
        };
        checks.push(Check { name: "storage_speed".to_owned(), passed, detail, took_ms: millis(started) });
    }
    if !quick && speed.is_some() {
        let detail = match environment.speed_measured.as_ref().and_then(|last| last()) {
            Some(health) if health.steady_gflops > 0 => format!(
                "{} billion calculations a second when hot, {} in the first minute",
                health.steady_gflops, health.first_minute_gflops
            ),
            _ => "measured when the laptop is next idle and plugged in, for ten minutes".to_owned(),
        };
        checks.push(Check { name: "gpu_speed".to_owned(), passed: true, detail: cut(&detail), took_ms: 0 });
    }
    let report = finish(checks.list, version, (upload_kbps, download_kbps), environment.min_upload_kbps);
    Report { other_linux: others.ok(), ..report }
}

fn names(quick: bool, speed: bool) -> Vec<&'static str> {
    let mut names = vec![
        "distro_registered",
        "lockdown_config",
        "other_linux_apps",
        "gpu_visible",
        "container_runtime",
        "runner",
        "scratch_encryption",
        "kernel_current",
    ];
    if !quick {
        names.extend([
            "gpu_in_container",
            "lockdown",
            "network_lockdown",
            "gpu_scrub",
            "windows_current",
            "gpu_driver_current",
        ]);
    }
    names.extend(["clock", "disk"]);
    if !quick && speed {
        names.extend(["storage_speed", "gpu_speed"]);
    }
    names
}

fn finish(
    checks: Vec<Check>,
    distro_version: String,
    (upload_kbps, download_kbps): (Option<u32>, Option<u32>),
    floor_kbps: u32,
) -> Report {
    let passed = !checks.is_empty() && checks.iter().all(|check| check.passed);
    Report {
        checks,
        passed,
        distro_version,
        facts: Vec::new(),
        upload_kbps,
        upload_cap_kbps: upload_kbps.map(|measured| crate::fair_use::cap_kbps(measured, floor_kbps)),
        download_kbps,
        other_linux: None,
    }
}

fn timed(name: &str, check: impl FnOnce() -> (bool, String)) -> Check {
    let started = Instant::now();
    let (passed, detail) = check();
    Check { name: name.to_owned(), passed, detail: cut(&detail), took_ms: millis(started) }
}

fn millis(started: Instant) -> u64 {
    u64::try_from(started.elapsed().as_millis()).unwrap_or(u64::MAX)
}

fn first_line(text: &str) -> String {
    cut(text.lines().map(str::trim).find(|line| !line.is_empty()).unwrap_or("no output"))
}

fn last_line(text: &str) -> String {
    cut(text.lines().map(str::trim).rfind(|line| !line.is_empty()).unwrap_or("no output"))
}

/// At most 200 characters: details are one line for the admin console.
fn cut(text: &str) -> String {
    text.chars().take(200).collect()
}

/// Kilobits a second for `bytes` in `took`.
#[must_use]
pub fn kbit_per_second(bytes: usize, took: Duration) -> u32 {
    let seconds = took.as_secs_f64().max(0.001);
    // Under 2^53 for any real transfer; a line faster than 4 Tbit/s is clamped, not wrapped.
    #[allow(clippy::cast_precision_loss, clippy::cast_possible_truncation, clippy::cast_sign_loss)]
    let speed = ((bytes as f64) * 8.0 / 1_000.0 / seconds).round().min(f64::from(u32::MAX)) as u32;
    speed
}

/// Megabits a second for `bytes` in `took`.
#[must_use]
pub fn mbit_per_second(bytes: usize, took: Duration) -> u64 {
    let seconds = took.as_secs_f64().max(0.001);
    // Under 2^53 for any real transfer, so the cast is exact enough for a speed shown in whole Mbit/s.
    #[allow(clippy::cast_precision_loss, clippy::cast_possible_truncation, clippy::cast_sign_loss)]
    let speed = ((bytes as f64) * 8.0 / 1_000_000.0 / seconds).round() as u64;
    speed
}

#[cfg(test)]
mod tests {
    use idleo_release::wsl::fake::FakeWsl;

    use super::*;
    use crate::telemetry::{FakeGpus, FakeModel};

    const GPU: &str = "NVIDIA GeForce RTX 4080 Laptop GPU";

    /// A job runner that answers as told.
    struct FakeRunner {
        hello: Result<jobcore::protocol::HelloAnswer, String>,
        checks: Vec<jobcore::protocol::Check>,
    }

    fn check(name: &str, status: CheckStatus, detail: &str) -> jobcore::protocol::Check {
        jobcore::protocol::Check { name: name.to_owned(), status, detail: detail.to_owned() }
    }

    impl FakeRunner {
        fn healthy() -> Self {
            Self {
                hello: Ok(jobcore::protocol::HelloAnswer {
                    runner_version: "0.1.0".to_owned(),
                    distro_version: "0.1.0".to_owned(),
                    gpu: true,
                    rules_loaded: true,
                    scratch_free_bytes: 50_000_000_000,
                    development: false,
                    blocklist_version: "2026-10-22".to_owned(),
                    takes_secrets: true,
                    takes_pieces: true,
                    memory_mb: 7_900,
                }),
                checks: vec![
                    check("sandbox_rules", CheckStatus::Passed, "loaded"),
                    check("scratch_encryption", CheckStatus::Passed, "opened, written, read, closed and erased"),
                    check("scratch_disk", CheckStatus::Passed, "made, written and removed"),
                    check(
                        "kernel_current",
                        CheckStatus::Passed,
                        "6.18.58.1-microsoft-standard-WSL2, at least 6.18.54.1",
                    ),
                    check("gpu_devices", CheckStatus::Passed, &format!("{GPU}, 12282 MiB; a job sees only /dev/dxg")),
                    check("gpu_scrub", CheckStatus::Passed, "cleared 11.2 GB in 0.9 s"),
                    check("leftovers", CheckStatus::Passed, "nothing is left from finished sessions"),
                    check(
                        "network_lockdown",
                        CheckStatus::Passed,
                        "the home network is unreachable and the internet is reachable",
                    ),
                    check("cuda_matmul", CheckStatus::Skipped, "the job image isn't downloaded yet"),
                ],
            }
        }

        fn with(mut self, check: jobcore::protocol::Check) -> Self {
            self.checks.retain(|existing| existing.name != check.name);
            self.checks.push(check);
            self
        }
    }

    impl RunnerChecks for FakeRunner {
        fn hello(&self) -> Pin<Box<dyn Future<Output = Result<jobcore::protocol::HelloAnswer, String>> + Send + '_>> {
            Box::pin(async move { self.hello.clone() })
        }

        fn checks(
            &self,
            _cuda_image: Option<String>,
            quick: bool,
        ) -> Pin<Box<dyn Future<Output = Result<Vec<jobcore::protocol::Check>, String>> + Send + '_>> {
            Box::pin(async move {
                Ok(self
                    .checks
                    .iter()
                    .filter(|c| {
                        !quick
                            || matches!(
                                c.name.as_str(),
                                "sandbox_rules"
                                    | "scratch_encryption"
                                    | "scratch_disk"
                                    | "leftovers"
                                    | "kernel_current"
                            )
                    })
                    .cloned()
                    .collect())
            })
        }
    }

    use jobcore::protocol::CheckStatus;

    fn environment(fake: &FakeWsl, free_gb: u64) -> Environment {
        with_runner(fake, free_gb, FakeRunner::healthy())
    }

    fn with_runner(fake: &FakeWsl, free_gb: u64, runner: FakeRunner) -> Environment {
        let free: fn(&std::path::Path) -> std::io::Result<u64> =
            if free_gb >= 100 { |_| Ok(120_000_000_000) } else { |_| Ok(12_000_000_000) };
        Environment {
            wsl: Arc::new(fake.clone()),
            distro_version: Some("0.1.0".to_owned()),
            gpus: Arc::new(FakeGpus::new(1, &FakeModel { name: GPU.to_owned(), vram_mb: 12_282 })),
            disk_dir: PathBuf::from("/disk"),
            free_bytes: free,
            skip: None,
            runner: Some(Arc::new(runner)),
            cuda_image: None,
            min_upload_kbps: 5_000,
            minimums: Some(minimums(0)),
            quiet: None,
            speed_measured: None,
            clock_offset: None,
        }
    }

    /// A laptop whose Windows is `behind` updates behind its minimum, with a current driver.
    fn minimums(behind: u32) -> Arc<crate::minimums::Guard> {
        use idleo_release::minimums::{Minimums, WindowsVersion};
        let current = Minimums::built_in().a_current_windows();
        let windows = WindowsVersion { revision: current.revision - behind, ..current };
        let model = FakeModel { name: GPU.to_owned(), vram_mb: 12_282 };
        let gpus = FakeGpus::new(1, &model).with_driver(&Minimums::built_in().a_current_driver());
        let nowhere = std::path::Path::new("/nowhere");
        Arc::new(crate::minimums::Guard::open(nowhere, Box::new(move || Ok(windows.clone())), Arc::new(gpus)))
    }

    fn healthy() -> FakeWsl {
        let fake = FakeWsl::ready();
        fake.state().distros.insert("IdleO-0.1.0".to_owned(), "/disk".to_owned());
        let mut state = fake.state();
        state.exec.insert("cat".to_owned(), (0, WSL_CONF.to_owned()));
        state.exec.insert("nvidia-smi".to_owned(), (0, format!("{GPU}\n")));
        state.exec.insert("/usr/local/share/idleo/verify-lockdown.sh".to_owned(), (0, "PASS all\n".to_owned()));
        drop(state);
        fake
    }

    struct FastLine;

    impl SpeedCheck for FastLine {
        fn measure(&self) -> Pin<Box<dyn Future<Output = Result<Speed, String>> + Send + '_>> {
            Box::pin(async {
                Ok(Speed { detail: "up 48 Mbit/s, down 96 Mbit/s".to_owned(), up_kbps: 48_000, down_kbps: 96_000 })
            })
        }
    }

    #[tokio::test]
    async fn a_healthy_laptop_passes_every_check() {
        let fake = healthy();
        let report = run(&environment(&fake, 120), false, Some(&FastLine)).await;
        let names: Vec<_> = report.checks.iter().map(|check| check.name.as_str()).collect();
        assert_eq!(
            names,
            [
                "distro_registered",
                "lockdown_config",
                "other_linux_apps",
                "gpu_visible",
                "container_runtime",
                "runner",
                "scratch_encryption",
                "kernel_current",
                "gpu_in_container",
                "lockdown",
                "network_lockdown",
                "gpu_scrub",
                "windows_current",
                "gpu_driver_current",
                "clock",
                "disk",
                "storage_speed",
                "gpu_speed"
            ]
        );
        assert!(report.passed, "{report:?}");
        assert_eq!(report.distro_version, "0.1.0");
        assert_eq!(report.to_message().checks.len(), 18);
        let in_container = report.checks.iter().find(|c| c.name == "gpu_in_container").unwrap();
        assert!(
            in_container.detail.contains("CUDA calculation skipped: the job image isn't downloaded yet"),
            "{in_container:?}"
        );
    }

    #[tokio::test]
    async fn a_windows_missing_its_fixes_fails_the_test_but_never_an_updates_trial() {
        let fake = healthy();
        let old = Environment { minimums: Some(minimums(1)), ..environment(&fake, 120) };
        let report = run(&old, false, None).await;
        let failed: Vec<_> = report.checks.iter().filter(|check| !check.passed).collect();
        assert_eq!(failed.len(), 1, "{failed:?}");
        assert_eq!(failed[0].name, "windows_current");
        assert!(failed[0].detail.contains("missing security fixes"), "{failed:?}");
        assert!(run(&old, true, None).await.passed, "an update's trial goes on");
    }

    #[tokio::test]
    async fn the_report_says_how_fast_the_laptop_uploads_and_how_much_of_it_jobs_may_use() {
        let fake = healthy();
        let report = run(&environment(&fake, 120), false, Some(&FastLine)).await;
        // 48 Mbit/s up: jobs may use half, 24 Mbit/s.
        assert_eq!((report.upload_kbps, report.upload_cap_kbps), (Some(48_000), Some(24_000)));
        let message = report.to_message();
        assert_eq!((message.upload_kbps, message.upload_cap_kbps), (48_000, 24_000));

        // A slow line: half of it is under the floor, so the floor it is.
        let mut slow = environment(&fake, 120);
        slow.min_upload_kbps = 30_000;
        assert_eq!(run(&slow, false, Some(&FastLine)).await.upload_cap_kbps, Some(30_000));

        // No speed check in this self-test (a quick one): nothing is said, and the control plane keeps what it had.
        let quick = run(&environment(&fake, 120), true, Some(&FastLine)).await;
        assert_eq!((quick.upload_kbps, quick.upload_cap_kbps), (None, None));
        assert_eq!((quick.to_message().upload_kbps, quick.to_message().upload_cap_kbps), (0, 0));
    }

    #[tokio::test]
    async fn the_report_also_says_how_fast_it_downloads() {
        let fake = healthy();
        let report = run(&environment(&fake, 120), false, Some(&FastLine)).await;
        assert_eq!(report.download_kbps, Some(96_000));
        assert_eq!(report.to_message().download_kbps, 96_000);

        let quick = run(&environment(&fake, 120), true, Some(&FastLine)).await;
        assert_eq!((quick.download_kbps, quick.to_message().download_kbps), (None, 0));
    }

    #[tokio::test]
    async fn a_requested_run_hears_of_each_check_as_it_ends_and_its_message_carries_the_run_id() {
        let fake = healthy();
        let heard = std::sync::Mutex::new(Vec::new());
        let sink = |check: &Check| heard.lock().unwrap().push(check.name.clone());

        let report = run_with(&environment(&fake, 120), false, Some(&FastLine), Some(&sink)).await;

        let names: Vec<_> = report.checks.iter().map(|check| check.name.clone()).collect();
        assert_eq!(*heard.lock().unwrap(), names, "every check, once, in the order it ran");
        assert_eq!(report.to_message_for("run-1").run_id, "run-1");
        assert_eq!(report.to_message().run_id, "", "a self-test the agent ran on its own answers no request");
    }

    #[tokio::test]
    async fn a_run_that_stops_early_has_still_told_the_sink_what_it_found() {
        let fake = FakeWsl::ready();
        let heard = std::sync::Mutex::new(Vec::new());
        let sink = |check: &Check| heard.lock().unwrap().push((check.name.clone(), check.passed));

        let report = run_with(&environment(&fake, 120), false, None, Some(&sink)).await;

        assert!(!report.passed);
        assert_eq!(*heard.lock().unwrap(), [("distro_registered".to_owned(), false)]);
    }

    #[tokio::test]
    async fn quick_leaves_out_the_slow_checks() {
        let fake = healthy();
        let report = run(&environment(&fake, 120), true, Some(&FastLine)).await;
        let names: Vec<_> = report.checks.iter().map(|check| check.name.as_str()).collect();
        assert_eq!(
            names,
            [
                "distro_registered",
                "lockdown_config",
                "other_linux_apps",
                "gpu_visible",
                "container_runtime",
                "runner",
                "scratch_encryption",
                "kernel_current",
                "clock",
                "disk"
            ]
        );
        assert!(report.passed);
    }

    #[tokio::test]
    async fn each_problem_fails_its_check() {
        let fake = healthy();
        fake.state().exec.insert("cat".to_owned(), (0, "[automount]\nenabled = true\n".to_owned()));
        fake.state().exec.insert("nvidia-smi".to_owned(), (9, "NVIDIA-SMI has failed".to_owned()));
        let report = run(&environment(&fake, 10), true, None).await;
        let failed: Vec<_> = report.checks.iter().filter(|c| !c.passed).map(|c| c.name.as_str()).collect();
        assert_eq!(failed, ["lockdown_config", "gpu_visible", "disk"]);
        assert!(!report.passed);

        let missing = FakeWsl::ready();
        let report = run(&environment(&missing, 120), true, None).await;
        assert_eq!(report.checks.len(), 1, "nothing else can run without the distribution");
        assert!(!report.passed);
    }

    #[tokio::test]
    async fn the_job_runner_has_to_answer_with_the_rules_loaded_and_a_scratch_disk_that_works() {
        let fake = healthy();
        let down = FakeRunner { hello: Err("the socket isn't there".to_owned()), ..FakeRunner::healthy() };
        let report = run(&with_runner(&fake, 120, down), true, None).await;
        let runner = report.checks.iter().find(|c| c.name == "runner").unwrap();
        assert!(!runner.passed && runner.detail.contains("doesn't answer"), "{runner:?}");

        let mut unruled = FakeRunner::healthy();
        unruled.hello.as_mut().unwrap().rules_loaded = false;
        let report = run(&with_runner(&fake, 120, unruled), true, None).await;
        assert!(
            report.checks.iter().any(|c| c.name == "runner" && !c.passed && c.detail.contains("rules aren't loaded"))
        );

        let no_disk = FakeRunner::healthy().with(check("scratch_disk", CheckStatus::Failed, "mkfs failed"));
        let report = run(&with_runner(&fake, 120, no_disk), true, None).await;
        assert!(report.checks.iter().any(|c| c.name == "runner" && !c.passed && c.detail.contains("mkfs failed")));
        assert!(!report.passed);

        let leaking = FakeRunner::healthy().with(check(
            "leftovers",
            CheckStatus::Failed,
            "left from finished sessions: 1 process",
        ));
        let report = run(&with_runner(&fake, 120, leaking), true, None).await;
        assert!(
            report.checks.iter().any(|c| c.name == "runner" && !c.passed && c.detail.contains("1 process")),
            "a runner that leaks fails the self-test"
        );
        assert!(!report.passed);
    }

    #[tokio::test]
    async fn a_job_that_can_reach_the_home_network_fails_the_self_test_and_being_offline_does_not() {
        let fake = healthy();
        let open = FakeRunner::healthy().with(check(
            "network_lockdown",
            CheckStatus::Failed,
            "a job can reach the home network: 192.168.1.1:80",
        ));
        let report = run(&with_runner(&fake, 120, open), false, None).await;
        let lockdown = report.checks.iter().find(|c| c.name == "network_lockdown").unwrap();
        assert!(!lockdown.passed && lockdown.detail.contains("192.168.1.1:80"), "{lockdown:?}");
        assert!(!report.passed);

        let offline = FakeRunner::healthy().with(check(
            "network_lockdown",
            CheckStatus::Skipped,
            "the internet wasn't tried because this machine is offline",
        ));
        let report = run(&with_runner(&fake, 120, offline), false, None).await;
        let lockdown = report.checks.iter().find(|c| c.name == "network_lockdown").unwrap();
        assert!(lockdown.passed && lockdown.detail.starts_with("skipped: "), "{lockdown:?}");
        assert!(report.passed, "{report:?}");
    }

    #[tokio::test]
    async fn a_kernel_that_cant_encrypt_a_scratch_disk_fails_the_self_test_and_a_development_one_only_says_so() {
        let fake = healthy();
        let plain = FakeRunner::healthy().with(check(
            "scratch_encryption",
            CheckStatus::Failed,
            "scratch disks can't be encrypted, so no job will run: cryptsetup: Cannot initialize crypto backend",
        ));
        let report = run(&with_runner(&fake, 120, plain), true, None).await;
        let encryption = report.checks.iter().find(|c| c.name == "scratch_encryption").unwrap();
        assert!(!encryption.passed && encryption.detail.contains("no job will run"), "{encryption:?}");
        assert!(!report.passed, "a laptop that can't encrypt isn't listed");

        let development = FakeRunner::healthy().with(check(
            "scratch_encryption",
            CheckStatus::Skipped,
            "a development distribution makes plain scratch disks here: no dm-crypt",
        ));
        let report = run(&with_runner(&fake, 120, development), true, None).await;
        let encryption = report.checks.iter().find(|c| c.name == "scratch_encryption").unwrap();
        assert!(encryption.passed && encryption.detail.starts_with("skipped: "), "{encryption:?}");
        assert!(report.passed, "{report:?}");

        // A runner that doesn't run the check at all (an older one) is not trusted with a renter's files.
        let mut older = FakeRunner::healthy();
        older.checks.retain(|c| c.name != "scratch_encryption");
        let report = run(&with_runner(&fake, 120, older), true, None).await;
        let encryption = report.checks.iter().find(|c| c.name == "scratch_encryption").unwrap();
        assert!(!encryption.passed && encryption.detail.contains("didn't run it"), "{encryption:?}");
    }

    #[tokio::test]
    async fn an_old_kernel_or_a_gpu_that_cant_be_cleared_fails_and_other_linux_apps_are_only_counted() {
        let fake = healthy();
        fake.add_foreign("Asha's Ubuntu");
        let report = run(&environment(&fake, 120), false, None).await;
        assert!(report.passed, "other Linux apps fail nothing: {report:?}");
        assert_eq!(report.other_linux.as_deref(), Some(["Asha's Ubuntu".to_owned()].as_slice()));
        let message = report.to_message();
        assert_eq!(message.other_linux_apps, Some(1));
        assert!(!format!("{message:?}").contains("Asha"), "which they are never leaves the laptop");

        for (name, words) in [("kernel_current", "is older than 6.18.54.1"), ("gpu_scrub", "no job will run")] {
            let bad = FakeRunner::healthy().with(check(name, CheckStatus::Failed, words));
            let report = run(&with_runner(&fake, 120, bad), false, None).await;
            assert!(report.checks.iter().any(|c| c.name == name && !c.passed && c.detail.contains(words)), "{name}");
            assert!(!report.passed, "{name}");
        }
    }

    #[tokio::test]
    async fn the_cuda_calculation_runs_when_the_image_is_here_and_a_wrong_answer_fails_the_gpu_check() {
        let fake = healthy();
        let ran = FakeRunner::healthy().with(check(
            "cuda_matmul",
            CheckStatus::Passed,
            "matmul ok on NVIDIA GeForce RTX 4080 Laptop GPU",
        ));
        let report = run(&with_runner(&fake, 120, ran), false, None).await;
        let gpu = report.checks.iter().find(|c| c.name == "gpu_in_container").unwrap();
        assert!(gpu.passed && gpu.detail.contains("matmul ok on"), "{gpu:?}");

        let wrong =
            FakeRunner::healthy().with(check("cuda_matmul", CheckStatus::Failed, "the GPU and the CPU disagree"));
        let report = run(&with_runner(&fake, 120, wrong), false, None).await;
        let gpu = report.checks.iter().find(|c| c.name == "gpu_in_container").unwrap();
        assert!(!gpu.passed && gpu.detail.contains("the GPU and the CPU disagree"), "{gpu:?}");
    }

    #[tokio::test]
    async fn linux_macos_and_fake_gpus_skip_everything_and_pass() {
        let fake = FakeWsl::default();
        let skipped = Environment { skip: Some("not a Windows host".to_owned()), ..environment(&fake, 120) };
        let report = run(&skipped, false, None).await;
        assert!(report.passed);
        assert!(report.checks.iter().all(|check| check.detail.starts_with("skipped")));
        assert!(fake.state().calls.is_empty(), "wsl.exe was never run");
    }

    #[test]
    fn speeds_are_megabits_a_second() {
        assert_eq!(mbit_per_second(SPEED_TEST_BYTES, Duration::from_secs(1)), 268);
    }
}
