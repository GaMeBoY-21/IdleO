//! What the setup steps need from the machine (ADR 0033), behind [`System`]: the real Windows implementation in the
//! program, and [`fake::FakeSystem`] for the tests on the Mac. Installing and removing go through
//! [`idleo_release::install::Machine`], which `System` extends, so setup and the uninstaller remove the same things.

use std::path::Path;

use idleo_agent::link::{LinkError, Linked, Progress};
use idleo_agent::self_test::Report;
use idleo_release::channel::LinkState;
use idleo_release::download::DownloadError;
use idleo_release::install::Machine;
use idleo_release::manifest::Artifact;
use idleo_release::minimums::WindowsVersion;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::scrub::Identity;

/// A GPU, as NVML sees it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Gpu {
    /// Marketing name, for example `NVIDIA GeForce RTX 4080 Laptop GPU`.
    pub name: String,
    /// Total memory, in MB.
    pub vram_mb: i32,
    /// The NVIDIA driver, for example "572.16".
    pub driver: String,
    /// CUDA compute capability, for example "8.9"; empty when the driver wouldn't say.
    pub compute_capability: String,
}

/// The latest release, as `GET /v1/agent-releases/latest` gives it: the manifest exactly as signed, its signature,
/// and links valid for an hour.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Latest {
    /// The manifest's bytes.
    pub manifest: Vec<u8>,
    /// The raw signature.
    pub signature: Vec<u8>,
    /// The app zip's link.
    pub app_url: String,
    /// The distro tarball's link.
    pub distro_url: String,
    /// The newest minimums for Windows and the driver with their signature (ADR 0092), when IdleO has published some.
    pub minimums: Option<(Vec<u8>, Vec<u8>)>,
    /// The time IdleO's answer was sent (its `Date`), to tell a clock that is badly wrong.
    pub server_time: Option<time::OffsetDateTime>,
}

/// One measurement, as `POST /v1/host-installs/{id}/events` takes it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstallEvent {
    /// The step, `click` or `setup_opened` / `listed`.
    pub step: String,
    /// `started`, `passed`, `failed` or `fixed`.
    pub outcome: String,
    /// Why it failed, or which button a click was.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    /// How long the step took.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub duration_ms: Option<u64>,
    /// When, on this machine's clock.
    #[serde(with = "time::serde::rfc3339")]
    pub at: time::OffsetDateTime,
    /// The setup app's version.
    pub setup_version: String,
    /// The Windows build, once known.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub windows_build: Option<u32>,
    /// The GPU's model, once known.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub gpu_model: Option<String>,
    /// Why it failed, in words, already scrubbed ([`crate::scrub::detail`]) and at most 2,000 characters.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
}

/// IdleO didn't take a batch of measurements.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Rejected {
    /// What to say in a few characters: the HTTP status such as `422`, or `no answer`.
    pub status: String,
    /// What it answered, for the setup log.
    pub answer: String,
}

/// What a development build asks the self-test to find out besides its checks (`idleo-agent self-test --facts`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct FactsRequest {
    /// Our storage's `host:port`, for the reachability fact.
    pub storage: Option<String>,
}

/// The machine, as setup sees it.
#[allow(async_fn_in_trait)] // Used through generics only; the futures never cross threads.
pub trait System: Machine {
    /// The laptop's memory, in MB, when Windows says.
    fn total_memory_mb(&self) -> Option<u64>;

    /// Which Windows this is: its build and revision, and what edition.
    ///
    /// # Errors
    /// If it can't be read.
    fn windows_version(&self) -> Result<WindowsVersion, String>;

    /// The NVIDIA GPUs, through NVML; empty if there are none.
    ///
    /// # Errors
    /// If NVML can't be loaded (no NVIDIA driver at all).
    fn gpus(&self) -> Result<Vec<Gpu>, String>;

    /// Whether an NVIDIA graphics card is in the laptop at all, with a driver or not and switched on or not, as Windows'
    /// list of display adapters has it. It tells "install the driver" from "this laptop has only Intel or AMD graphics".
    fn nvidia_card(&self) -> bool;

    /// Whether firmware virtualization is on (or a hypervisor already runs).
    fn virtualization_enabled(&self) -> bool;

    /// The folders `OneDrive` keeps in step with the cloud (Windows' `OneDrive`, `OneDriveConsumer` and `OneDriveCommercial`).
    fn synced_folders(&self) -> Vec<std::path::PathBuf>;

    /// Whether Windows is waiting for a restart to finish an update.
    fn restart_pending(&self) -> bool;

    /// Whether the connection is metered, as Windows says; unknown counts as not.
    fn metered(&self) -> bool;

    /// The owner's `.wslconfig`, if there is one.
    fn wslconfig(&self) -> Option<String>;

    /// Free bytes on the drive the app installs to.
    ///
    /// # Errors
    /// If it can't be read.
    fn free_disk_bytes(&self) -> Result<u64, String>;

    /// Whether the laptop runs on battery now.
    fn on_battery(&self) -> bool;

    /// Whether the processor is ARM, which IdleO doesn't support yet.
    fn is_arm(&self) -> bool;

    /// Whether Windows runs in S mode, which only runs apps from the Microsoft Store.
    fn is_s_mode(&self) -> bool;

    /// Whether the PC is set to go through a proxy.
    fn proxy_configured(&self) -> bool;

    /// Opens an installed IdleO's window.
    fn open_idleo(&self);

    /// Where a diagnostics zip is saved: somewhere that survives an undo.
    fn diagnostics_folder(&self) -> std::path::PathBuf;

    /// What WSL, the driver and the job runner say, for the diagnostics ([`idleo_release::diagnostics::laptop`]).
    fn laptop_notes(&self) -> Vec<(String, String)>;

    /// Shows a file in Explorer.
    fn reveal(&self, path: &Path);

    /// Who made the laptop, lowercase, for the help page: `asus`, `msi`, `lenovo`, `hp`, `acer`, `dell` or `other`.
    fn maker(&self) -> String;

    /// The latest release.
    ///
    /// # Errors
    /// If IdleO can't be reached, or there's no release.
    async fn latest(&self) -> Result<Latest, String>;

    /// Downloads one file of a release, resuming, checked against its size and SHA-256.
    ///
    /// # Errors
    /// See [`DownloadError`].
    async fn download(
        &self,
        url: &str,
        dest: &Path,
        artifact: &Artifact,
        progress: &mut (dyn FnMut(u64, u64) + Send),
    ) -> Result<(), DownloadError>;

    /// Runs the installed agent's `self-test --json` against a distro version, with `--facts` when asked.
    ///
    /// # Errors
    /// If it can't be run or its output read.
    fn self_test(&self, agent: &Path, distro_version: &str, facts: Option<&FactsRequest>) -> Result<Report, String>;

    /// Whether this machine already has its identity (it's linked).
    fn linked(&self) -> bool;

    /// Links this machine by approval (`idleo_agent::link`), with the install's id.
    ///
    /// # Errors
    /// See [`LinkError`].
    async fn link(
        &self,
        install_id: Uuid,
        gpus: &[Gpu],
        progress: &mut dyn FnMut(Progress),
    ) -> Result<Linked, LinkError>;

    /// Starts the launcher, which starts the agent and the tray.
    ///
    /// # Errors
    /// If it can't be started.
    fn start_launcher(&self) -> Result<(), String>;

    /// Waits for the agent to tell the tray where the host stands (its first `HostStatus`).
    ///
    /// # Errors
    /// If it doesn't in time.
    async fn wait_listed(&self) -> Result<LinkState, String>;

    /// Opens an address in the browser.
    fn open_url(&self, url: &str);

    /// Restarts Windows now.
    ///
    /// # Errors
    /// If it can't.
    fn restart_windows(&self) -> Result<(), String>;

    /// Copies this setup program to `to`, so it survives the restart even if the download is deleted.
    ///
    /// # Errors
    /// If it can't be copied.
    fn copy_self(&self, to: &Path) -> Result<(), String>;

    /// Who and what a report must not name: the profile folder, the user and the computer.
    fn identity(&self) -> Identity;

    /// Sends measurements once, with a short wait. They're best effort: setup carries on whatever the answer, but
    /// says in the log (and in a development build on the last screen) when IdleO didn't take them.
    ///
    /// # Errors
    /// If IdleO answered with anything but success, or didn't answer.
    async fn send_events(&self, install_id: Uuid, events: Vec<InstallEvent>) -> Result<(), Rejected>;
}

/// A machine for tests: the fake disk, registry and `wsl.exe` of [`idleo_release::install::fake`], and every other
/// answer scripted.
#[cfg(test)]
pub mod fake {
    use std::collections::VecDeque;
    use std::path::{Path, PathBuf};

    use idleo_agent::link::{LinkError, Linked, Progress};
    use idleo_agent::self_test::{Check, Report};
    use idleo_release::channel::LinkState;
    use idleo_release::download::DownloadError;
    use idleo_release::install::Machine;
    use idleo_release::install::fake::FakeMachine;
    use idleo_release::manifest::Artifact;
    use idleo_release::minimums::{Minimums, WindowsVersion};
    use idleo_release::paths::Layout;
    use idleo_release::registry::Registry;
    use idleo_release::wsl::Runner;
    use uuid::Uuid;

    use super::{FactsRequest, Gpu, Identity, InstallEvent, Latest, Rejected, System};

    /// A value the fake changes behind `&self`, shareable between threads as `Machine` requires.
    #[derive(Debug, Default)]
    pub struct Shared<T>(std::sync::Mutex<T>);

    impl<T> Shared<T> {
        /// A shared value.
        pub fn new(value: T) -> Self {
            Self(std::sync::Mutex::new(value))
        }

        /// Reads it.
        pub fn borrow(&self) -> std::sync::MutexGuard<'_, T> {
            self.0.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
        }

        /// Changes it.
        pub fn borrow_mut(&self) -> std::sync::MutexGuard<'_, T> {
            self.borrow()
        }
    }

    /// Where a test makes the program stop dead, as if the laptop lost power: the call never returns.
    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    pub enum Hang {
        /// Fetching the release, in the first step.
        Latest,
        /// Downloading, in the third.
        Download,
        /// Linking, in the seventh.
        Link,
        /// Waiting for the first status, in the last.
        Listed,
        /// Right after this step's work, once its progress is saved and before the next begins.
        After(&'static str),
    }

    /// How a link attempt goes.
    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    pub enum LinkGoes {
        /// Approved.
        Approved,
        /// "This isn't my laptop."
        Denied,
        /// Nobody approved in time.
        Expired,
    }

    /// The fake machine.
    #[allow(clippy::struct_excessive_bools)] // Facts about the pretend laptop, each its own.
    pub struct FakeSystem {
        /// The disk, registry and `wsl.exe`.
        pub machine: FakeMachine,
        /// Which Windows it runs; each check reads the front, and the last one stays.
        pub windows: Shared<VecDeque<WindowsVersion>>,
        /// The GPUs; each check reads the front, and the last one stays.
        pub gpus: Shared<VecDeque<Vec<Gpu>>>,
        /// Firmware virtualization.
        pub virtualization: bool,
        /// An NVIDIA card is in the laptop, whatever NVML sees.
        pub nvidia_card: bool,
        /// The folders `OneDrive` keeps.
        pub synced: Vec<PathBuf>,
        /// A Windows update waits for a restart, until the fake WSL's restart.
        pub restart_pending: Shared<bool>,
        /// A metered connection.
        pub metered: bool,
        /// The owner's `.wslconfig`.
        pub wslconfig: Shared<Option<String>>,
        /// How far IdleO's clock is from the laptop's, in seconds, as each fetch sees it; the last one stays.
        pub server_offset: Shared<VecDeque<i64>>,
        /// How many fetches fail as a certificate out of date by the laptop's clock does.
        pub clock_errors: Shared<u32>,
        /// How many self-tests in a row say the GPU isn't in the distribution.
        pub gpu_not_in_linux: Shared<u32>,
        /// How many self-tests in a row find the distribution offline.
        pub linux_offline: Shared<u32>,
        /// Free disk.
        pub free_bytes: u64,
        /// Its memory, in MB.
        pub memory_mb: u64,
        /// On battery.
        pub on_battery: bool,
        /// Where the program stops dead, if a test says so.
        pub hang_at: Option<Hang>,
        /// How many times fetching the release fails before it works.
        pub latest_fails: Shared<u32>,
        /// What the next download fails with, once.
        pub download_error: Shared<Option<String>>,
        /// The next download finishes and the file is taken away, as an antivirus does, once.
        pub quarantine: Shared<bool>,
        /// How many checks still say "on battery" before the laptop is plugged in; none: it never is.
        pub plugs_in_after: Shared<Option<u32>>,
        /// An ARM processor.
        pub arm: bool,
        /// Windows in S mode.
        pub s_mode: bool,
        /// A proxy is set.
        pub proxy: bool,
        /// How many times the installed IdleO was opened.
        pub opened_idleo: Shared<usize>,
        /// Files shown in Explorer.
        pub revealed: Shared<Vec<PathBuf>>,
        /// The release, or why it can't be had.
        pub latest: Result<Latest, String>,
        /// The files the release's links serve, by link.
        pub files: Vec<(String, Vec<u8>)>,
        /// Whether the self-test passes.
        pub self_test_passes: bool,
        /// The self-test's checks when a test wants its own; else one, `gpu_in_container`.
        pub self_test_checks: Option<Vec<Check>>,
        /// The facts the self-test finds when it is asked for them.
        pub facts: Vec<idleo_agent::facts::Fact>,
        /// Whether, and how, each self-test was asked for facts.
        pub facts_asked: Shared<Vec<Option<FactsRequest>>>,
        /// Who the fake laptop's owner is.
        pub identity: Identity,
        /// When set, IdleO refuses every batch of measurements with this status.
        pub reject_events: Option<Rejected>,
        /// How many batches were offered, taken or not.
        pub batches_offered: Shared<usize>,
        /// The size in bytes of each batch, as it goes on the wire.
        pub batch_bytes: Shared<Vec<usize>>,
        /// How each link attempt goes, in turn.
        pub links: Shared<VecDeque<LinkGoes>>,
        /// What the host's first status says.
        pub listed: LinkState,
        /// Addresses opened.
        pub opened: Shared<Vec<String>>,
        /// Measurements sent.
        pub events: Shared<Vec<InstallEvent>>,
        /// Whether Windows was restarted.
        pub restarted: Shared<bool>,
        /// Whether the launcher was started.
        pub started: Shared<bool>,
    }

    /// A card with a driver new enough.
    #[must_use]
    pub fn card(name: &str, vram_mb: i32, compute_capability: &str) -> Gpu {
        Gpu {
            name: name.to_owned(),
            vram_mb,
            driver: Minimums::built_in().a_current_driver(),
            compute_capability: compute_capability.to_owned(),
        }
    }

    /// The RTX laptop every test starts with.
    #[must_use]
    pub fn rtx() -> Gpu {
        card("NVIDIA GeForce RTX 4080 Laptop GPU", 12_282, "8.9")
    }

    impl FakeSystem {
        /// A laptop that passes everything, with WSL ready; `latest` and `files` are a release.
        #[must_use]
        pub fn new(latest: Latest, files: Vec<(String, Vec<u8>)>) -> Self {
            Self {
                machine: FakeMachine::new(),
                windows: Shared::new(VecDeque::from([Minimums::built_in().a_current_windows()])),
                gpus: Shared::new(VecDeque::from([vec![rtx()]])),
                virtualization: true,
                nvidia_card: true,
                synced: Vec::new(),
                restart_pending: Shared::new(false),
                metered: false,
                wslconfig: Shared::new(None),
                server_offset: Shared::new(VecDeque::from([0])),
                clock_errors: Shared::new(0),
                gpu_not_in_linux: Shared::new(0),
                linux_offline: Shared::new(0),
                free_bytes: 200_000_000_000,
                memory_mb: 16_200,
                on_battery: false,
                hang_at: None,
                latest_fails: Shared::new(0),
                download_error: Shared::new(None),
                quarantine: Shared::new(false),
                plugs_in_after: Shared::new(None),
                arm: false,
                s_mode: false,
                proxy: false,
                opened_idleo: Shared::new(0),
                revealed: Shared::new(Vec::new()),
                latest: Ok(latest),
                files,
                self_test_passes: true,
                self_test_checks: None,
                facts: Vec::new(),
                facts_asked: Shared::new(Vec::new()),
                identity: Identity {
                    profile: r"C:\Users\Asha Rao".into(),
                    user: "Asha".into(),
                    machine: "TESTRIG-7".into(),
                },
                reject_events: None,
                batches_offered: Shared::new(0),
                batch_bytes: Shared::new(Vec::new()),
                links: Shared::new(VecDeque::from([LinkGoes::Approved])),
                listed: LinkState::PendingApproval,
                opened: Shared::new(Vec::new()),
                events: Shared::new(Vec::new()),
                restarted: Shared::new(false),
                started: Shared::new(false),
            }
        }
    }

    impl Machine for FakeSystem {
        fn layout(&self) -> &Layout {
            self.machine.layout()
        }

        fn registry(&self) -> &dyn Registry {
            self.machine.registry()
        }

        fn wsl_runner(&self) -> &dyn Runner {
            self.machine.wsl_runner()
        }

        fn shortcut_path(&self) -> PathBuf {
            self.machine.shortcut_path()
        }

        fn create_shortcut(&self, link: &Path, target: &Path, arguments: &str) -> std::io::Result<()> {
            self.machine.create_shortcut(link, target, arguments)
        }
    }

    // The fake answers at once; the trait is async for the real machine.
    #[allow(clippy::unused_async_trait_impl)]
    impl System for FakeSystem {
        fn windows_version(&self) -> Result<WindowsVersion, String> {
            let mut windows = self.windows.borrow_mut();
            let front = windows.front().cloned().ok_or("no Windows")?;
            if windows.len() > 1 {
                windows.pop_front();
            }
            Ok(front)
        }

        fn gpus(&self) -> Result<Vec<Gpu>, String> {
            let mut gpus = self.gpus.borrow_mut();
            let front = gpus.front().cloned().unwrap_or_default();
            if gpus.len() > 1 {
                gpus.pop_front();
            }
            Ok(front)
        }

        fn nvidia_card(&self) -> bool {
            self.nvidia_card
        }

        fn virtualization_enabled(&self) -> bool {
            self.virtualization
        }

        fn synced_folders(&self) -> Vec<PathBuf> {
            self.synced.clone()
        }

        fn restart_pending(&self) -> bool {
            *self.restart_pending.borrow()
        }

        fn metered(&self) -> bool {
            self.metered
        }

        fn wslconfig(&self) -> Option<String> {
            self.wslconfig.borrow().clone()
        }

        fn free_disk_bytes(&self) -> Result<u64, String> {
            Ok(self.free_bytes)
        }

        fn total_memory_mb(&self) -> Option<u64> {
            Some(self.memory_mb)
        }

        fn on_battery(&self) -> bool {
            if !self.on_battery {
                return false;
            }
            match &mut *self.plugs_in_after.borrow_mut() {
                Some(0) => false,
                Some(left) => {
                    *left -= 1;
                    true
                }
                None => true,
            }
        }

        fn is_arm(&self) -> bool {
            self.arm
        }

        fn is_s_mode(&self) -> bool {
            self.s_mode
        }

        fn proxy_configured(&self) -> bool {
            self.proxy
        }

        fn open_idleo(&self) {
            *self.opened_idleo.borrow_mut() += 1;
        }

        fn diagnostics_folder(&self) -> PathBuf {
            self.machine.root.path().join("Downloads")
        }

        fn laptop_notes(&self) -> Vec<(String, String)> {
            vec![("wsl-version.txt".to_owned(), "WSL version: 3.0.5.0".to_owned())]
        }

        fn reveal(&self, path: &Path) {
            self.revealed.borrow_mut().push(path.to_owned());
        }

        fn maker(&self) -> String {
            "asus".into()
        }

        async fn latest(&self) -> Result<Latest, String> {
            if self.hang_at == Some(Hang::Latest) {
                std::future::pending::<()>().await;
            }
            {
                let mut fails = self.latest_fails.borrow_mut();
                if *fails > 0 {
                    *fails -= 1;
                    return Err("no route to host".to_owned());
                }
            }
            {
                let mut fails = self.clock_errors.borrow_mut();
                if *fails > 0 {
                    *fails -= 1;
                    return Err("error sending request: invalid peer certificate: NotValidYet".to_owned());
                }
            }
            let offset = {
                let mut offsets = self.server_offset.borrow_mut();
                let front = offsets.front().copied().unwrap_or(0);
                if offsets.len() > 1 {
                    offsets.pop_front();
                }
                front
            };
            self.latest.clone().map(|latest| Latest {
                server_time: Some(time::OffsetDateTime::now_utc() + time::Duration::seconds(offset)),
                ..latest
            })
        }

        async fn download(
            &self,
            url: &str,
            dest: &Path,
            artifact: &Artifact,
            progress: &mut (dyn FnMut(u64, u64) + Send),
        ) -> Result<(), DownloadError> {
            if self.hang_at == Some(Hang::Download) {
                std::future::pending::<()>().await;
            }
            if let Some(error) = self.download_error.borrow_mut().take() {
                return Err(DownloadError::Download(error));
            }
            let bytes = self
                .files
                .iter()
                .find(|(link, _)| link == url)
                .map(|(_, bytes)| bytes.clone())
                .ok_or_else(|| DownloadError::Download("404".into()))?;
            std::fs::create_dir_all(dest.parent().expect("a folder")).expect("writable");
            std::fs::write(dest, &bytes).expect("writable");
            progress(bytes.len() as u64, artifact.size);
            if std::mem::take(&mut *self.quarantine.borrow_mut()) {
                let _ = std::fs::remove_file(dest);
                return Ok(());
            }
            let matches = idleo_release::download::matches(dest, artifact).await.unwrap_or(false);
            if matches {
                Ok(())
            } else {
                let _ = std::fs::remove_file(dest);
                Err(DownloadError::Verify("not the release's file".into()))
            }
        }

        fn self_test(
            &self,
            agent: &Path,
            distro_version: &str,
            facts: Option<&FactsRequest>,
        ) -> Result<Report, String> {
            assert!(agent.exists(), "the installed agent runs the self-test");
            self.facts_asked.borrow_mut().push(facts.cloned());
            let mut checks = self.self_test_checks.clone().unwrap_or_else(|| {
                vec![Check {
                    name: "gpu_in_container".into(),
                    passed: self.self_test_passes,
                    detail: format!("distro {distro_version}"),
                    took_ms: 900,
                }]
            });
            let take = |count: &Shared<u32>| {
                let mut left = count.borrow_mut();
                let now = *left > 0;
                *left = left.saturating_sub(1);
                now
            };
            if take(&self.gpu_not_in_linux) {
                checks.push(Check {
                    name: "gpu_visible".into(),
                    passed: false,
                    detail: "nvidia-smi lists \"\", not NVIDIA GeForce RTX 4080 Laptop GPU".into(),
                    took_ms: 300,
                });
            }
            if take(&self.linux_offline) {
                checks.push(Check {
                    name: "network_lockdown".into(),
                    passed: true,
                    detail: format!(
                        "skipped: the home network is unreachable; {}",
                        idleo_agent::self_test::MACHINE_OFFLINE
                    ),
                    took_ms: 4_000,
                });
            }
            let passed = checks.iter().all(|check| check.passed);
            let facts = if facts.is_some() { self.facts.clone() } else { Vec::new() };
            Ok(Report {
                passed,
                checks,
                distro_version: distro_version.into(),
                facts,
                upload_kbps: None,
                upload_cap_kbps: None,
                download_kbps: None,
                other_linux: None,
                gpu_speed: None,
            })
        }

        fn linked(&self) -> bool {
            self.layout().agent_dir().join("host.json").exists()
        }

        async fn link(
            &self,
            _install_id: Uuid,
            gpus: &[Gpu],
            progress: &mut dyn FnMut(Progress),
        ) -> Result<Linked, LinkError> {
            if self.hang_at == Some(Hang::Link) {
                std::future::pending::<()>().await;
            }
            assert!(!gpus.is_empty(), "the approval page shows the GPU");
            progress(Progress::Asking);
            progress(Progress::ApproveAt {
                url: "https://app.idleo.test/link/42/".into(),
                expires_in: std::time::Duration::from_secs(600),
            });
            progress(Progress::Waiting);
            let goes = self.links.borrow_mut().pop_front().unwrap_or(LinkGoes::Approved);
            match goes {
                LinkGoes::Approved => {
                    progress(Progress::Enrolling);
                    let dir = self.layout().agent_dir();
                    std::fs::create_dir_all(&dir).expect("writable");
                    std::fs::write(dir.join("host.json"), "{}").expect("writable");
                    Ok(Linked {
                        host_id: Uuid::nil(),
                        host_name: "Nikki's laptop".into(),
                        owner_hint: Some("n".into()),
                        not_after: time::OffsetDateTime::now_utc(),
                    })
                }
                LinkGoes::Denied => Err(LinkError::Denied),
                LinkGoes::Expired => Err(LinkError::Expired),
            }
        }

        fn start_launcher(&self) -> Result<(), String> {
            *self.started.borrow_mut() = true;
            Ok(())
        }

        async fn wait_listed(&self) -> Result<LinkState, String> {
            if self.hang_at == Some(Hang::Listed) {
                std::future::pending::<()>().await;
            }
            Ok(self.listed)
        }

        fn open_url(&self, url: &str) {
            self.opened.borrow_mut().push(url.to_owned());
        }

        fn restart_windows(&self) -> Result<(), String> {
            *self.restarted.borrow_mut() = true;
            Ok(())
        }

        fn copy_self(&self, to: &Path) -> Result<(), String> {
            std::fs::create_dir_all(to.parent().expect("a folder")).map_err(|e| e.to_string())?;
            std::fs::write(to, "IdleO-Setup").map_err(|e| e.to_string())
        }

        fn identity(&self) -> Identity {
            self.identity.clone()
        }

        async fn send_events(&self, _install_id: Uuid, events: Vec<InstallEvent>) -> Result<(), Rejected> {
            if let Some(Hang::After(step)) = self.hang_at
                && events.iter().any(|event| event.step == step && event.outcome == "passed")
            {
                std::future::pending::<()>().await;
            }
            *self.batches_offered.borrow_mut() += 1;
            let wire = serde_json::json!({ "events": events }).to_string();
            self.batch_bytes.borrow_mut().push(wire.len());
            if let Some(rejected) = &self.reject_events {
                return Err(rejected.clone());
            }
            self.events.borrow_mut().extend(events);
            Ok(())
        }
    }
}
