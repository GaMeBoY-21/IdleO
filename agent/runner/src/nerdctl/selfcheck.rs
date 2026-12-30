//! The self-test's checks of this distribution (ADR 0035), run by `Request::SelfCheck`: the sandbox's rules are loaded, a
//! scratch disk can be encrypted (ADR 0038) and made and removed, a throwaway container on a session network can't reach the home network (and can
//! reach the internet, when there is one), and, once the job image is on the laptop, a real CUDA calculation runs in it.

use std::collections::BTreeMap;
use std::net::Ipv4Addr;
use std::time::Duration;

use jobcore::kernel::{self, Standing};
use jobcore::protocol::{Check, CheckStatus, GpuSpeed, SPEED_METHOD, Spec};
use tokio::sync::watch;

use super::{Nerdctl, SELF_CHECK_IMAGE, nerdctl};
use crate::container::Plan;
use crate::machine::{Machine, Stream};
use crate::sandbox;

/// A probe finishes within this, or it's a failure.
const PROBE_LIMIT: Duration = Duration::from_secs(45);
/// What the self-test's throwaway containers are called.
const PROBE_NAME: &str = "selfcheck";
/// The sites the probe's container may look up: reaching one shows the internet works, and one may be down.
const REACHABLE: [&str; 3] = ["pypi.org", "huggingface.co", "github.com"];
/// A public address that answers on 443, and that no session is let reach without looking it up.
const BARE: &str = "1.1.1.1:443";

/// A CUDA matrix multiply on the GPU, checked against the CPU's answer.
const MATMUL: &str = "import torch\ntorch.backends.cuda.matmul.allow_tf32 = False\n\
a = torch.randn(512, 512, device='cuda')\nb = torch.randn(512, 512, device='cuda')\n\
assert torch.allclose((a @ b).cpu(), a.cpu() @ b.cpu(), rtol=1e-3, atol=1e-2), 'the GPU and the CPU disagree'\n\
print('matmul ok on', torch.cuda.get_device_name(0))";

/// The speed measurement finishes within this, starting `PyTorch` included, or it's a failure.
const SPEED_LIMIT: Duration = Duration::from_mins(13);
/// What the speed measurement's container is called.
const SPEED_NAME: &str = "speed";

/// How fast the GPU calculates (method 2, [`SPEED_METHOD`]): two 4096 by 4096 matrices of 32-bit numbers multiplied over and
/// over for ten minutes, as training and running a model mostly do, which is long enough for a laptop to get as hot as it gets.
/// The first minute, after five seconds to get going, shows what it does cold; the last two minutes are the speed it keeps.
/// Each multiplication is 2 n^3 calculations. It needs 200 MB of the GPU's memory, which every card that may host has.
const SPEED: &str = "import time, torch\n\
torch.backends.cuda.matmul.allow_tf32 = False\n\
n, total = 4096, 600.0\n\
a = torch.randn(n, n, device='cuda')\nb = torch.randn(n, n, device='cuda')\nc = torch.empty(n, n, device='cuda')\n\
torch.mm(a, b, out=c)\ntorch.cuda.synchronize()\n\
start = time.monotonic()\nfirst, last = [None, 0, None], [None, 0, None]\n\
while True:\n\
    for _ in range(8): torch.mm(a, b, out=c)\n\
    torch.cuda.synchronize()\n\
    now = time.monotonic()\n\
    for window, from_, to in ((first, 5.0, 60.0), (last, total - 120.0, total)):\n\
        if from_ <= now - start <= to + 1.0:\n\
            if window[0] is None: window[0] = now\n\
            else: window[1], window[2] = window[1] + 8, now\n\
    if now - start >= total and last[1]: break\n\
speed = lambda w: round(w[1] * 2 * n ** 3 / (w[2] - w[0]) / 1e9) if w[1] else 0\n\
print('speed', speed(last), int(now - start), speed(first))";

/// What [`SPEED`] printed: `speed 9120 600 9800`.
fn speed_of(printed: &str) -> Option<GpuSpeed> {
    let mut words = printed.lines().find_map(|line| line.strip_prefix("speed "))?.split_whitespace();
    let gflops = words.next()?.parse().ok().filter(|gflops| *gflops > 0)?;
    let seconds = words.next()?.parse().ok().filter(|seconds| *seconds >= 540)?;
    let first_gflops = words.next()?.parse().ok()?;
    Some(GpuSpeed { gflops, first_gflops, method: SPEED_METHOD, seconds })
}

fn check(name: &str, status: CheckStatus, detail: impl Into<String>) -> Check {
    Check { name: name.to_owned(), status, detail: detail.into() }
}

pub(super) struct Probe {
    pub(super) exit_code: i32,
    pub(super) stdout: String,
    network: String,
}

impl Nerdctl {
    pub(super) async fn checks(&self, cuda_image: Option<&str>, quick: bool) -> Vec<Check> {
        let mut checks = vec![
            match self.sandbox_ready().await {
                Ok(()) => {
                    let rules = &sandbox::hash()[..12];
                    let detail =
                        format!("loaded, version {rules}; IdleO's own services can't reach the home network either");
                    check("sandbox_rules", CheckStatus::Passed, detail)
                }
                Err(why) => check("sandbox_rules", CheckStatus::Failed, why),
            },
            self.encryption_check().await,
            self.scratch_check().await,
            self.leftovers_check().await,
            self.blocklist_check(),
            Self::kernel_check(),
        ];
        if !quick {
            checks.push(self.gpu_devices_check().await);
            checks.push(self.gpu_scrub_check().await);
            checks.push(self.network_check().await);
            checks.push(self.cuda_check(cuda_image).await);
        }
        checks
    }

    /// `kernel_current` (ADR 0081): the kernel a job would share with the rest of this laptop has the fixes it must have.
    fn kernel_check() -> Check {
        const NAME: &str = "kernel_current";
        let release = std::fs::read_to_string("/proc/sys/kernel/osrelease").unwrap_or_default();
        let release = release.trim();
        match kernel::running(release) {
            Standing::Current => check(NAME, CheckStatus::Passed, format!("{release}, at least {}", kernel::minimum())),
            Standing::TooOld(minimum) => check(
                NAME,
                CheckStatus::Failed,
                format!(
                    "WSL's Linux kernel {release} is older than {minimum}, which closes {}: run Windows Update or wsl --update, then restart",
                    kernel::closes()
                ),
            ),
            Standing::Unknown if Self::development() => check(
                NAME,
                CheckStatus::Skipped,
                format!("a development distribution runs on this machine's own kernel, {release}, not WSL's"),
            ),
            Standing::Unknown => check(
                NAME,
                CheckStatus::Failed,
                format!("{release} isn't Microsoft's kernel for WSL, so its fixes aren't known"),
            ),
        }
    }

    /// `gpu_devices` (ADR 0081): a container with the GPU, started as a job is, sees the GPU and no other device, and can't write
    /// to the driver's files.
    async fn gpu_devices_check(&self) -> Check {
        const NAME: &str = "gpu_devices";
        if !Self::gpu_present() {
            return check(NAME, CheckStatus::Skipped, "no GPU is visible in this distribution");
        }
        let look = "nvidia-smi --query-gpu=name,memory.total --format=csv,noheader || exit 1; echo ---; ls /dev; echo ---; cat /proc/self/mountinfo";
        let probe = match self
            .probe(PROBE_NAME, SELF_CHECK_IMAGE, "bash", vec!["-c".to_owned(), look.to_owned()], true)
            .await
        {
            Ok(probe) => probe,
            Err(why) => return check(NAME, CheckStatus::Failed, why),
        };
        let mut parts = probe.stdout.split("---\n");
        let (gpu, devices, mounts) =
            (parts.next().unwrap_or_default(), parts.next().unwrap_or_default(), parts.next().unwrap_or_default());
        let gpu = gpu.lines().next().unwrap_or_default().trim();
        let beyond = crate::gpu::beyond_the_gpu(devices, mounts);
        if probe.exit_code != 0 || devices.is_empty() || mounts.is_empty() {
            check(NAME, CheckStatus::Failed, format!("nvidia-smi didn't run in a container: {gpu}"))
        } else if beyond.is_empty() {
            check(
                NAME,
                CheckStatus::Passed,
                format!("{gpu}; a job sees only /dev/dxg and the driver's files, read-only"),
            )
        } else {
            check(NAME, CheckStatus::Failed, format!("a job is given more than the GPU: {}", beyond.join(", ")))
        }
    }

    /// `gpu_scrub` (ADR 0081): the GPU's memory can be cleared between sessions.
    async fn gpu_scrub_check(&self) -> Check {
        const NAME: &str = "gpu_scrub";
        if !Self::gpu_present() {
            return check(NAME, CheckStatus::Skipped, "no GPU is visible in this distribution");
        }
        match self.clear_gpu_again().await {
            Ok(line) => check(NAME, CheckStatus::Passed, line.replace(" before this session", "")),
            Err(why) => check(
                NAME,
                CheckStatus::Failed,
                format!("the GPU's memory can't be cleared, so no job will run: {why}"),
            ),
        }
    }

    /// `abuse_blocklist` (ADR 0038): the runner has a list to judge sessions by. Without one it would judge them by nothing, so
    /// it says so; it also reports the version, which is how a newer list is seen to have arrived.
    fn blocklist_check(&self) -> Check {
        let list = self.blocklist.get();
        if list.version().is_empty() {
            return check(
                "abuse_blocklist",
                CheckStatus::Failed,
                "no blocklist is loaded, so sessions would be judged by nothing",
            );
        }
        let (names, hashes, pools) = list.counts();
        check(
            "abuse_blocklist",
            CheckStatus::Passed,
            format!("version {}: {names} names, {hashes} builds and {pools} pools", list.version()),
        )
    }

    /// Nothing is left from finished sessions: no container, process, mount, loop device, scratch file or session network that no
    /// session running now holds. In the quick check too: it reads the distribution and starts nothing.
    async fn leftovers_check(&self) -> Check {
        let left = self.what_is_left().await;
        if left.is_empty() {
            check("leftovers", CheckStatus::Passed, "nothing is left from finished sessions")
        } else {
            check("leftovers", CheckStatus::Failed, format!("left from finished sessions: {}", left.join(", ")))
        }
    }

    /// `scratch_encryption`: a small encrypted volume is made with a key of its own, written, read, closed and erased, and its
    /// image never held what was written in the clear. A release distribution runs no job without it; a development one warns
    /// (skipped, with why) and makes plain disks.
    async fn encryption_check(&self) -> Check {
        const NAME: &str = "scratch_encryption";
        match self.encryption_round_trip().await {
            Ok(detail) => check(NAME, CheckStatus::Passed, detail),
            Err(why) if Self::development() => check(
                NAME,
                CheckStatus::Skipped,
                format!("a development distribution makes plain scratch disks here: {why}"),
            ),
            Err(why) => {
                check(NAME, CheckStatus::Failed, format!("scratch disks can't be encrypted, so no job will run: {why}"))
            }
        }
    }

    async fn scratch_check(&self) -> Check {
        let scratch = match self.make_scratch("selfcheck-scratch", 64).await {
            Ok(scratch) => scratch,
            Err(why) => return check("scratch_disk", CheckStatus::Failed, why),
        };
        let wrote = std::fs::write(scratch.work.join("probe"), vec![0_u8; 1024 * 1024]);
        let free = self.scratch_free(&scratch);
        self.remove_scratch(&scratch).await;
        let gone = !scratch.root.exists();
        match (wrote, gone) {
            (Err(why), _) => check("scratch_disk", CheckStatus::Failed, format!("writing to it failed: {why}")),
            (Ok(()), false) => check("scratch_disk", CheckStatus::Failed, "it couldn't be removed"),
            (Ok(()), true) => check(
                "scratch_disk",
                CheckStatus::Passed,
                format!("made, written ({} MiB free) and removed", free >> 20),
            ),
        }
    }

    /// Runs `args` in `image` in a container with the sandbox's flags, and returns what it printed.
    pub(super) async fn probe(
        &self,
        name: &str,
        image: &str,
        entrypoint: &str,
        args: Vec<String>,
        gpu: bool,
    ) -> Result<Probe, String> {
        self.probe_until((name, image, entrypoint, args, gpu), PROBE_LIMIT, watch::channel(false).1).await
    }

    /// [`Self::probe`], allowed `limit`, and ended at once when `stop` turns true.
    async fn probe_until(
        &self,
        (name, image, entrypoint, args, gpu): (&str, &str, &str, Vec<String>, bool),
        limit: Duration,
        mut stop: watch::Receiver<bool>,
    ) -> Result<Probe, String> {
        let container_name = format!("idleo-{name}");
        let scratch = self.make_scratch(name, 64).await?;
        let plan = Plan {
            name: container_name.clone(),
            session: name.to_owned(),
            attempt: 0,
            network: String::new(),
            dns: Ipv4Addr::UNSPECIFIED,
            spec: Spec {
                image: image.to_owned(),
                args,
                env: BTreeMap::new(),
                memory_mb: 2048,
                cpu_millicores: 1000,
                pids_limit: 256,
                scratch_mb: 64,
                max_runtime_secs: limit.as_secs().max(60),
                checkpoint_interval_secs: 0,
                gpu,
                internet: Some(REACHABLE.iter().map(|site| (*site).to_owned()).collect()),
                ..Spec::default()
            },
            work: scratch.work.clone(),
            input: scratch.input.clone(),
            resume: None,
            logs: scratch.logs(),
            upload_cap_kbps: 0,
            secrets: Vec::new(),
            slots: Vec::new(),
            development: Self::development(),
            entrypoint: Some(entrypoint.to_owned()),
        };
        let result = async {
            let container = self.start_container(plan).await.map_err(|why| why.to_string())?;
            let mut output = container.take_output();
            let mut text = String::new();
            let collecting = tokio::time::timeout(limit, async {
                let exit = container.wait();
                tokio::pin!(exit);
                let mut exit_code = None;
                loop {
                    tokio::select! {
                        exited = &mut exit, if exit_code.is_none() => exit_code = Some(exited.code),
                        chunk = async { match output.as_mut() { Some(rx) => rx.recv().await, None => std::future::pending().await } } => match chunk {
                            Some((Stream::Stdout, bytes)) => text.push_str(&String::from_utf8_lossy(&bytes)),
                            Some((Stream::Stderr, _)) => {}
                            None => {
                                output = None;
                            }
                        },
                    }
                    if exit_code.is_some() && output.is_none() {
                        return exit_code.unwrap_or(-1);
                    }
                }
            });
            let collected = tokio::select! {
                collected = collecting => collected.map_err(|_| "the probe didn't finish in time".to_owned()),
                // A sender that has gone never stops it: the limit does.
                () = stopped(&mut stop) => {
                    Err("it was stopped".to_owned())
                }
            };
            let network = nerdctl(&["inspect", "--format", "{{range .NetworkSettings.Networks}}{{.NetworkID}}{{end}}", &container_name])
                .await
                .map(|out| out.stdout.trim().to_owned())
                .unwrap_or_default();
            container.remove().await;
            collected.map(|exit_code| Probe { exit_code, stdout: text, network })
        }
        .await;
        self.remove_scratch(&scratch).await;
        result
    }

    async fn network_check(&self) -> Check {
        const NAME: &str = "network_lockdown";
        let mut targets: Vec<String> = [
            "10.0.0.1:80",
            "10.255.255.254:80",
            "172.16.0.1:80",
            "172.31.255.254:80",
            "192.168.0.1:80",
            "192.168.1.1:80",
            "169.254.169.254:80",
            "100.64.0.1:80",
        ]
        .map(str::to_owned)
        .to_vec();
        let route = std::fs::read_to_string("/proc/net/route").unwrap_or_default();
        if let Some(gateway) = sandbox::default_gateway(&route) {
            targets.push(format!("{gateway}:80"));
            targets.push(format!("{gateway}:443"));
        }
        let own = sandbox::own_addresses(&std::fs::read_to_string("/proc/net/fib_trie").unwrap_or_default());
        targets.extend(own.iter().filter(|address| !address.is_loopback()).map(|address| format!("{address}:80")));
        // The session network's own gateway, the distribution's address on the bridge: nothing on this machine is reachable.
        targets.push("172.30.0.1:80".to_owned());
        targets.push(BARE.to_owned());
        let sites = REACHABLE.map(|site| format!("{site}:443"));
        let script = format!(
            "for t in {} {}; do ( timeout 3 bash -c \"exec 3<>/dev/tcp/${{t%:*}}/${{t#*:}}\" 2>/dev/null; echo \"$t $?\" ) & done; wait",
            targets.join(" "),
            sites.join(" ")
        );
        let probe = match self.probe(PROBE_NAME, SELF_CHECK_IMAGE, "bash", vec!["-c".to_owned(), script], false).await {
            Ok(probe) => probe,
            Err(why) => return check(NAME, CheckStatus::Failed, format!("the throwaway container didn't run: {why}")),
        };
        let _ = (&probe.exit_code, &probe.network);
        let mut reachable = Vec::new();
        let mut public_reached = false;
        let mut answered = 0;
        for line in probe.stdout.lines() {
            let Some((target, status)) = line.split_once(' ') else { continue };
            answered += 1;
            let blocked = status.trim() == "124";
            if sites.iter().any(|site| site == target) {
                public_reached |= status.trim() == "0";
            } else if !blocked {
                reachable.push(target.to_owned());
            }
        }
        if answered < targets.len() + sites.len() {
            return check(
                NAME,
                CheckStatus::Failed,
                format!("the probe answered for {answered} of {} addresses", targets.len() + sites.len()),
            );
        }
        if reachable.iter().any(|target| target == BARE) {
            return check(NAME, CheckStatus::Failed, "a job can reach a public address it never looked up");
        }
        if !reachable.is_empty() {
            return check(
                NAME,
                CheckStatus::Failed,
                format!("a job can reach the home network: {}", reachable.join(", ")),
            );
        }
        if public_reached {
            return check(NAME, CheckStatus::Passed, "the home network is unreachable and the internet is reachable");
        }
        // Not reached from the job. If this machine can't reach it either, it's offline, which isn't a failure.
        let online = tokio::time::timeout(
            Duration::from_secs(4),
            tokio::net::TcpStream::connect((Ipv4Addr::new(1, 1, 1, 1), 443)),
        )
        .await
        .is_ok_and(|connected| connected.is_ok());
        if online {
            check(
                NAME,
                CheckStatus::Failed,
                "the home network is unreachable, but so is the internet, which this machine can reach",
            )
        } else {
            check(
                NAME,
                CheckStatus::Skipped,
                format!("the home network is unreachable; {}", jobcore::protocol::MACHINE_OFFLINE),
            )
        }
    }

    /// How fast the GPU calculates in `image` (`Request::MeasureSpeed`), or why it couldn't be measured.
    pub(super) async fn speed(&self, image: &str, stop: watch::Receiver<bool>) -> Result<GpuSpeed, String> {
        if !Self::gpu_present() {
            return Err("no GPU is visible in this distribution".to_owned());
        }
        if !Self::image_present(image).await {
            return Err("the job image isn't downloaded yet".to_owned());
        }
        let script = vec!["-c".to_owned(), SPEED.to_owned()];
        let probe = self.probe_until((SPEED_NAME, image, "python", script, true), SPEED_LIMIT, stop).await?;
        if probe.exit_code != 0 {
            return Err(format!("the calculation failed (exit code {}): {}", probe.exit_code, probe.stdout.trim()));
        }
        speed_of(&probe.stdout).ok_or_else(|| format!("the calculation said {:?}", probe.stdout.trim()))
    }

    async fn cuda_check(&self, image: Option<&str>) -> Check {
        const NAME: &str = "cuda_matmul";
        let Some(image) = image else {
            return check(NAME, CheckStatus::Skipped, "the job image isn't downloaded yet");
        };
        if !Self::gpu_present() {
            return check(NAME, CheckStatus::Skipped, "no GPU is visible in this distribution");
        }
        if !Self::image_present(image).await {
            return check(NAME, CheckStatus::Skipped, "the job image isn't downloaded yet");
        }
        match self.probe(PROBE_NAME, image, "python", vec!["-c".to_owned(), MATMUL.to_owned()], true).await {
            Ok(probe) if probe.exit_code == 0 && probe.stdout.contains("matmul ok") => {
                check(NAME, CheckStatus::Passed, probe.stdout.trim().to_owned())
            }
            Ok(probe) => check(
                NAME,
                CheckStatus::Failed,
                format!("the calculation failed (exit code {}): {}", probe.exit_code, probe.stdout.trim()),
            ),
            Err(why) => check(NAME, CheckStatus::Failed, why),
        }
    }
}

/// Returns once `stop` turns true; never if its sender has gone.
async fn stopped(stop: &mut watch::Receiver<bool>) {
    let told = stop.wait_for(|stop| *stop).await.is_ok();
    if !told {
        std::future::pending::<()>().await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_speed_is_read_only_from_a_whole_measurement() {
        assert_eq!(
            speed_of("speed 9120 600 9800\n"),
            Some(GpuSpeed { gflops: 9120, first_gflops: 9800, method: SPEED_METHOD, seconds: 600 })
        );
        assert_eq!(speed_of("speed 9120 75 9800"), None, "too short to have got hot");
        assert_eq!(speed_of("speed 0 600 9800"), None);
        assert_eq!(speed_of("Traceback"), None);
    }
}
