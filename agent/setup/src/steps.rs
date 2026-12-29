//! The setup steps (ADR 0033), in order, each idempotent, with progress saved to `IdleO\setup\state.json` so a re-run
//! or the restart WSL may need picks up where it stopped.
//!
//! 1. `checks`: the release (its signature checked), a Windows and an NVIDIA driver with their security fixes
//!    (`idleo_release::minimums`, ADR 0092), an NVIDIA card that may host, virtualization on, 40 GB free plus the 20 GB a host keeps, and plugged in
//!    (a warning only). Each problem gets its one screen and one button; most check again every 10 seconds and carry
//!    on by themselves.
//! 2. `wsl`: WSL ready, updated (it and its Linux kernel have a minimum), or turned on, with the one restart it may need; and
//!    the owner's other Linux apps, which share it, named once (ADR 0081).
//! 3. `download`: the app zip and the distro tarball, resumed, checked against the signed manifest.
//! 4. `install`: the programs, `current`, the Run entry, the shortcut, the Uninstall entry and `agent.toml`.
//! 5. `distro`: our distribution imported.
//! 6. `self_test`: the installed agent's self-test.
//! 7. `link`: approval in the browser (click 3).
//! 8. `start`: the launcher, then the host's first status.
//!
//! Every step's start and end, and every click, are measured; when a step or a self-test
//! check fails, the words go with it (`detail`, scrubbed of the person and the machine), and the whole run is written to
//! the setup log. A development build can keep a failed install for troubleshooting instead of undoing it.

use std::path::PathBuf;
use std::time::Duration;

use idleo_agent::kernel;
use idleo_agent::link::{LinkError, Progress};
use idleo_agent::other_linux::OtherLinux;
use idleo_release::apps::Apps;
use idleo_release::cards::{self, Standing};
use idleo_release::channel::LinkState;
use idleo_release::clock;
use idleo_release::download::DownloadError;
use idleo_release::install::{self, RUN_KEY, RUN_VALUE, RUNONCE_KEY, RUNONCE_VALUE};
use idleo_release::manifest::{self, Manifest};
use idleo_release::minimums::{Minimums, WindowsVersion};
use idleo_release::paths;
use idleo_release::registry::Value;
use idleo_release::settings::{HostSettings, Limits};
use idleo_release::wsl::{self, MIN_WSL_VERSION, Wsl, WslState};
use serde::{Deserialize, Serialize};
use tokio::sync::mpsc;
use tokio::time::Instant;
use uuid::Uuid;

use crate::ipc::{DiskOffer, Facts, FromPage, Problem, StepView, ToPage};
use crate::log::{LoggingRunner, SetupLog};
use crate::reasons;
use crate::scrub::{self, Identity};
use crate::system::{FactsRequest, Gpu, InstallEvent, Latest, System};

/// The steps, in order.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Step {
    /// The laptop and the release.
    Checks,
    /// WSL.
    Wsl,
    /// The release's files.
    Download,
    /// The programs and the registry.
    Install,
    /// Our distribution.
    Distro,
    /// The installed agent's self-test.
    SelfTest,
    /// Approval in the browser.
    Link,
    /// The launcher, and the host's first status.
    Start,
}

impl Step {
    /// Every step, in order.
    pub const ALL: [Self; 8] =
        [Self::Checks, Self::Wsl, Self::Download, Self::Install, Self::Distro, Self::SelfTest, Self::Link, Self::Start];

    /// Its name in measurements.
    #[must_use]
    pub fn name(self) -> &'static str {
        match self {
            Self::Checks => "checks",
            Self::Wsl => "wsl",
            Self::Download => "download",
            Self::Install => "install",
            Self::Distro => "distro",
            Self::SelfTest => "self_test",
            Self::Link => "link",
            Self::Start => "start",
        }
    }

    /// Its plain words on the progress screen.
    #[must_use]
    pub fn label(self) -> &'static str {
        match self {
            Self::Checks => "Checking your laptop",
            Self::Wsl => "Turning on Windows' Linux support",
            Self::Download => "Downloading IdleO",
            Self::Install => "Installing IdleO",
            Self::Distro => "Setting up the separate space for renters' jobs",
            Self::SelfTest => "Testing the separate space",
            Self::Link => "Linking to your account",
            Self::Start => "Starting IdleO",
        }
    }
}

/// Where the app talks to, baked into the build.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Config {
    /// The control plane's REST address.
    pub api_url: String,
    /// The host site (ADR 0058), where the tray's Open dashboard goes.
    pub host_url: String,
    /// The public website, for the help pages.
    pub site_url: String,
    /// The agent endpoint's host.
    pub control_plane_host: String,
    /// The agent endpoint's port.
    pub control_plane_port: u16,
    /// Our root certificate, PEM.
    pub ca_root_pem: String,
    /// A development build's image registry, `host:port` (ADR 0035): written into the distribution so its runner can pull
    /// the development catalog's images over plain HTTP. Always `None` in a release build.
    pub registry: Option<String>,
    /// The build was signed with the code-signing certificate (`IDLEO_SIGN_WITH` was set when it was built). Until it is,
    /// the first screen says what Windows' `SmartScreen` showed and why.
    pub code_signed: bool,
}

/// Setup's saved progress.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SavedState {
    /// The install's id, for its measurements.
    pub install_id: Uuid,
    /// The steps done.
    pub completed: Vec<Step>,
    /// `setup_opened` has been sent.
    pub opened: bool,
    /// The disk limit chosen on the first screen, kept over a restart.
    #[serde(default)]
    pub disk_gb: Option<u32>,
}

/// How setup ended.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Ending {
    /// Set up; the host is pending (the pilot) or live.
    Done {
        /// Waiting for IdleO's check.
        pending: bool,
    },
    /// Windows is restarting; setup carries on after.
    Restarting,
    /// The owner chose to restart later; setup carries on after the restart.
    Later,
    /// A development build was told to keep what was installed so far, for troubleshooting. Nothing is linked or
    /// started, and the Run entry is gone; running setup again offers Repair.
    Kept,
    /// Stopped: by the owner ("Stop setting up?"), or because the laptop can't host, or something didn't pass. Whatever
    /// was done is undone.
    Undo,
    /// IdleO was already installed, and the owner chose Open IdleO: it opened, and setup has nothing more to do.
    OpenedExisting,
}

enum Stop {
    Ending(Ending),
}

impl From<Ending> for Stop {
    fn from(ending: Ending) -> Self {
        Self::Ending(ending)
    }
}

/// Free disk a host needs: 40 GB for the app, its Linux space and a job's files, plus the 20 GB a host keeps free.
pub const NEEDED_FREE_GB: u64 = 40 + 20;
/// How often a fix screen checks again by itself.
pub const RECHECK_EVERY: Duration = Duration::from_secs(10);
/// How many times a lost connection is retried by itself (waiting 2, 4 and 8 seconds) before the person is asked to check
/// theirs. A download carries on from the bytes it has.
pub const AUTO_RETRIES: u8 = 3;

/// The setup run.
#[allow(clippy::struct_excessive_bools)] // Facts about this run, each its own.
pub struct Engine<'a, S: System> {
    system: &'a S,
    config: Config,
    key: Option<[u8; 32]>,
    page: &'a mut dyn FnMut(ToPage),
    events: &'a mut mpsc::UnboundedReceiver<FromPage>,
    state: SavedState,
    current: Option<Step>,
    failed: Option<Step>,
    detail: Option<String>,
    note: Option<String>,
    latest: Option<(Latest, Manifest)>,
    gpus: Vec<Gpu>,
    windows_build: Option<u32>,
    pending_events: Vec<InstallEvent>,
    /// Why the step under way failed, for its measurement.
    reason: Option<String>,
    /// Where the host stood when it was first listed.
    listed: Option<LinkState>,
    /// A development build: it offers to keep a failed install, and says where the log is.
    dev_build: bool,
    /// Whom the reports must not name.
    identity: Identity,
    /// This run's log.
    log: SetupLog,
    /// Why the step under way failed, in words as they were (scrubbed when sent).
    failure: Option<String>,
    /// The failure was reported already, check by check.
    reported: bool,
    /// What IdleO answered when it didn't take a batch, until the end.
    report_problem: Option<String>,
    /// Batches refused or unanswered in a row; after [`GIVE_UP_REPORTING`] setup stops trying.
    report_failures: u8,
    /// Times in a row the connection failed without the person being asked: [`AUTO_RETRIES`] before a screen is shown.
    network_failures: u8,
    /// The diagnostics zip saved on this run, for "Show in folder".
    diagnostics: Option<PathBuf>,
    /// Windows' prompt for an administrator was explained on this run (and not declined since).
    permission_told: bool,
    /// The metered connection was named on this run.
    metered_told: bool,
    /// The clock's screen is showing.
    clock_shown: bool,
}

/// Refused or unanswered batches in a row after which setup stops reporting, so a server that is down costs a few
/// seconds, never the install.
pub const GIVE_UP_REPORTING: u8 = 3;
/// Most bytes of events in one request; the control plane takes 16 KiB.
const MAX_BATCH_BYTES: usize = 12 * 1024;

/// How a run ended, for the window's last screen.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Summary {
    /// A step didn't pass.
    pub failed: bool,
    /// The log's file.
    pub log: std::path::PathBuf,
    /// What IdleO answered when it didn't take setup's measurements.
    pub report_problem: Option<String>,
}

impl<'a, S: System> Engine<'a, S> {
    /// A run against `system`, telling the page through `page` and hearing it through `events`. `key` is the release
    /// key the manifest must verify against.
    pub fn new(
        system: &'a S,
        config: Config,
        key: Option<[u8; 32]>,
        page: &'a mut dyn FnMut(ToPage),
        events: &'a mut mpsc::UnboundedReceiver<FromPage>,
    ) -> Self {
        let path = system.layout().setup_state();
        let state = std::fs::read_to_string(&path)
            .ok()
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or(SavedState { install_id: Uuid::new_v4(), completed: Vec::new(), opened: false, disk_gb: None });
        Self {
            system,
            config,
            key,
            page,
            events,
            state,
            current: None,
            failed: None,
            detail: None,
            note: None,
            latest: None,
            gpus: Vec::new(),
            windows_build: None,
            pending_events: Vec::new(),
            reason: None,
            listed: None,
            dev_build: false,
            identity: system.identity(),
            log: SetupLog::new(&system.layout().logs(), time::OffsetDateTime::now_utc()),
            failure: None,
            reported: false,
            report_problem: None,
            report_failures: 0,
            network_failures: 0,
            diagnostics: None,
            permission_told: false,
            metered_told: false,
            clock_shown: false,
        }
    }

    /// A development build: failed installs can be kept, and the last screen says where the log is.
    #[must_use]
    pub fn dev_build(mut self, dev_build: bool) -> Self {
        self.dev_build = dev_build;
        self
    }

    /// How the run went, for the last screen.
    #[must_use]
    pub fn summary(&self) -> Summary {
        Summary { failed: self.failed.is_some(), log: self.log.path(), report_problem: self.report_problem.clone() }
    }

    /// `wsl.exe`, every command of it written to the log.
    fn wsl_tool(&self) -> Wsl<LoggingRunner<'a>> {
        Wsl::new(LoggingRunner::new(self.system.wsl_runner(), self.log.clone()))
    }

    /// What a development build's screens say about measurements IdleO didn't take.
    fn dev_report_problem(&self) -> Option<String> {
        self.dev_build.then(|| self.report_problem.clone()).flatten()
    }

    /// The install's id.
    #[must_use]
    pub fn install_id(&self) -> Uuid {
        self.state.install_id
    }

    fn save(&self) {
        let path = self.system.layout().setup_state();
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        if let Ok(text) = serde_json::to_vec_pretty(&self.state) {
            let _ = std::fs::write(path, text);
        }
    }

    fn measure(&mut self, step: &str, outcome: &str, reason: Option<String>, took: Option<Duration>) {
        self.measure_detail(step, outcome, reason, None, took);
    }

    /// A measurement with the words behind it: scrubbed of the person and the machine, and at most 2,000 characters.
    fn measure_detail(
        &mut self,
        step: &str,
        outcome: &str,
        reason: Option<String>,
        detail: Option<&str>,
        took: Option<Duration>,
    ) {
        debug_assert!(reason.as_deref().is_none_or(reasons::is_valid), "{reason:?} is not a reason code");
        let reason = reason.map(|reason| if reasons::is_valid(&reason) { reason } else { reasons::code(&reason) });
        let detail = detail.map(|detail| scrub::detail(detail, &self.identity)).filter(|detail| !detail.is_empty());
        self.pending_events.push(InstallEvent {
            step: step.to_owned(),
            outcome: outcome.to_owned(),
            reason,
            duration_ms: took.map(|took| u64::try_from(took.as_millis()).unwrap_or(u64::MAX)),
            at: time::OffsetDateTime::now_utc(),
            setup_version: idleo_agent::AGENT_VERSION.to_owned(),
            windows_build: self.windows_build,
            gpu_model: self.gpus.first().map(|gpu| gpu.name.clone()),
            detail,
        });
    }

    /// Notes why the step under way is failing: a short code for the measurement, the words for its detail.
    fn fail(&mut self, reason: impl Into<String>, words: impl std::fmt::Display) {
        self.reason = Some(reason.into());
        self.failure = Some(words.to_string());
    }

    fn click(&mut self, which: &str) {
        self.measure("click", "passed", Some(which.to_owned()), None);
    }

    /// Sends what's measured, in requests of at most 20 events and 12 KiB, each tried once. A batch IdleO doesn't take
    /// is written to the log and remembered for the last screen; after a few in a row, setup stops trying.
    async fn flush(&mut self) {
        let mut events = std::mem::take(&mut self.pending_events).into_iter().peekable();
        while events.peek().is_some() {
            let mut batch = Vec::new();
            let mut bytes = 0;
            while let Some(event) = events.peek() {
                let size = serde_json::to_string(event).map_or(0, |text| text.len() + 1);
                if !batch.is_empty() && (batch.len() >= 20 || bytes + size > MAX_BATCH_BYTES) {
                    break;
                }
                bytes += size;
                batch.extend(events.next());
            }
            if self.report_failures >= GIVE_UP_REPORTING {
                self.log.line(&format!(
                    "not reported to IdleO: {} measurements, after {GIVE_UP_REPORTING} failures",
                    batch.len()
                ));
                continue;
            }
            match self.system.send_events(self.state.install_id, batch.clone()).await {
                Ok(()) => self.report_failures = 0,
                Err(rejected) => {
                    self.report_failures += 1;
                    self.log.line(&format!(
                        "IdleO didn't take {} measurements: {} {}",
                        batch.len(),
                        rejected.status,
                        crate::log::trimmed(&rejected.answer, 500)
                    ));
                    self.report_problem = Some(rejected.status);
                }
            }
        }
    }

    fn show(&mut self, message: ToPage) {
        (self.page)(message);
    }

    fn show_progress(&mut self) {
        let steps = Step::ALL
            .iter()
            .map(|step| {
                let state = if Some(*step) == self.failed {
                    "failed"
                } else if self.state.completed.contains(step) {
                    "done"
                } else if Some(*step) == self.current {
                    "current"
                } else {
                    "waiting"
                };
                StepView {
                    label: step.label().to_owned(),
                    state: state.to_owned(),
                    detail: (Some(*step) == self.current).then(|| self.detail.clone()).flatten(),
                    percent: None,
                }
            })
            .collect();
        let note = self.note.clone();
        let overall = overall_percent(&self.state.completed, 0);
        self.show(ToPage::Progress { steps, note, overall });
    }

    /// The facts a problem's words may mention, as they are now.
    fn facts(&self) -> Facts {
        let free_gb = self.system.free_disk_bytes().unwrap_or(0) / 1_000_000_000;
        Facts {
            free_up_gb: NEEDED_FREE_GB.saturating_sub(free_gb),
            drive: drive_of(&self.system.layout().data().to_string_lossy()).unwrap_or_default(),
            free_gb,
            needed_gb: NEEDED_FREE_GB,
            file: String::new(),
            proxy: self.system.proxy_configured(),
            card: self.gpus.first().map(|gpu| gpu.name.clone()).unwrap_or_default(),
            card_mb: self.gpus.first().map_or(0, |gpu| gpu.vram_mb),
            driver: self.gpus.first().map(|gpu| gpu.driver.clone()).unwrap_or_default(),
            other_linux: Vec::new(),
            other_account: String::new(),
            download_gb: 0,
        }
    }

    /// Saves the diagnostics zip (scrubbed, no keys) and tells the page where it is.
    fn diagnostics(&mut self) {
        self.click(reasons::CLICK_DIAGNOSTICS);
        let system_text = format!(
            "Windows build {}\nGPU {}\nsetup {}\n",
            self.windows_build.map_or_else(|| "unknown".to_owned(), |build| build.to_string()),
            self.gpus.first().map_or_else(
                || "none found".to_owned(),
                |gpu| format!("{} {} MB, driver {}", gpu.name, gpu.vram_mb, gpu.driver)
            ),
            idleo_agent::AGENT_VERSION
        );
        let mut notes = vec![("system.txt".to_owned(), system_text)];
        notes.extend(self.system.laptop_notes());
        let layout = self.system.layout().clone();
        let written = idleo_release::diagnostics::write_zip(
            &layout,
            &self.identity,
            idleo_agent::AGENT_VERSION,
            time::OffsetDateTime::now_utc(),
            &notes,
            &self.system.diagnostics_folder(),
        );
        match written {
            Ok(path) => {
                self.log.line(&format!("diagnostics saved: {}", path.display()));
                self.diagnostics = Some(path.clone());
                self.show(ToPage::DiagnosticsSaved { path: path.display().to_string() });
            }
            Err(e) => {
                self.log.line(&format!("diagnostics couldn't be saved: {e}"));
                self.show(ToPage::DiagnosticsFailed { message: e.to_string() });
            }
        }
    }

    /// Shows the saved diagnostics in Explorer.
    fn show_diagnostics(&self) {
        if let Some(path) = &self.diagnostics {
            self.system.reveal(path);
        }
    }

    /// The next message from the page. "Yes, stop setting up" ends the run.
    async fn next_event(&mut self) -> Result<FromPage, Stop> {
        loop {
            match self.events.recv().await {
                Some(FromPage::ConfirmClose) | None => return Err(Ending::Undo.into()),
                // Diagnostics are offered on every failure screen, and mean the same wherever they're asked.
                Some(FromPage::Diagnostics) => self.diagnostics(),
                Some(FromPage::ShowDiagnostics) => self.show_diagnostics(),
                Some(FromPage::DiskLimit { gb }) => {
                    let (least, most) = Limits::DISK_RANGE;
                    self.state.disk_gb = Some(gb.clamp(least, most));
                    self.save();
                }
                Some(event) => return Ok(event),
            }
        }
    }

    /// What the first screen offers to change and says: the disk jobs may use, unless the owner already has a setting,
    /// and what a laptop with little memory won't be offered.
    fn before_installing(&self) -> (Option<DiskOffer>, Option<String>) {
        let chosen = idleo_agent::settings::path(&self.system.layout().agent_dir()).exists();
        let disk = (!chosen).then(|| {
            let gb = self
                .state
                .disk_gb
                .unwrap_or_else(|| Limits::default_disk_gb(self.system.free_disk_bytes().unwrap_or(0)));
            let mut choices = Limits::DISK_CHOICES.to_vec();
            choices.push(gb);
            choices.sort_unstable();
            choices.dedup();
            DiskOffer { gb, choices }
        });
        let memory_note = self
            .system
            .total_memory_mb()
            .filter(|total| Limits::default().memory_to_offer_mb(*total, None) < Limits::LEAST_JOB_MEMORY_MB)
            .map(|total| {
                format!(
                    "This laptop has {} GB of memory, and Windows gives renters' jobs half of it at most. It will be offered GPU tests only: running code and fine-tuning need a laptop with 16 GB.",
                    total.div_ceil(1024)
                )
            });
        (disk, memory_note)
    }

    /// Runs setup to its end. `resume` is set after the restart WSL needed.
    pub async fn run(&mut self, resume: bool) -> Ending {
        if !self.state.opened {
            self.state.opened = true;
            self.measure("setup_opened", "passed", None, None);
            self.save();
        }
        let ending = match self.steps(resume).await {
            Ok(ending) | Err(Stop::Ending(ending)) => ending,
        };
        if matches!(ending, Ending::Undo | Ending::Kept) {
            self.measure("setup_closed", "failed", self.failed.map(|step| step.name().to_owned()), None);
        }
        if ending == Ending::Kept {
            // Nothing starts by itself at sign-in while it is kept; Repair puts the entry back.
            let _ = self.system.registry().delete_value(RUN_KEY, RUN_VALUE);
        }
        self.log.line(&format!("setup ended: {ending:?}"));
        self.flush().await;
        ending
    }

    async fn steps(&mut self, resume: bool) -> Result<Ending, Stop> {
        let installed = install::is_installed(self.system);
        let linked = self.system.linked();
        let mut repair = false;
        // Stopped part-way and kept, or interrupted: some steps done, the last one never was.
        let unfinished = installed && !self.state.completed.is_empty() && !self.state.completed.contains(&Step::Start);
        let first = if resume && !self.state.completed.is_empty() {
            self.first_incomplete()
        } else if unfinished {
            let (disk, memory_note) = self.before_installing();
            self.show(ToPage::Welcome {
                disk,
                memory_note,
                already_set_up: false,
                dev_build: idleo_release::keys::DEV_BUILD,
                unfinished: true,
                demo: false,
                unsigned: !self.config.code_signed,
            });
            self.wait_for(&FromPage::SetUp).await?;
            self.click(reasons::CLICK_REPAIR);
            self.first_incomplete()
        } else if installed && linked {
            self.show(ToPage::Welcome {
                disk: None,
                memory_note: None,
                already_set_up: true,
                dev_build: idleo_release::keys::DEV_BUILD,
                unfinished: false,
                demo: false,
                unsigned: !self.config.code_signed,
            });
            // Open IdleO opens the installed one and ends setup; Repair checks everything again, and keeps the link.
            loop {
                match self.next_event().await? {
                    FromPage::SetUp => break,
                    FromPage::OpenIdleo => {
                        self.click(reasons::CLICK_OPEN_IDLEO);
                        self.system.open_idleo();
                        return Ok(Ending::OpenedExisting);
                    }
                    _ => {}
                }
            }
            self.click(reasons::CLICK_REPAIR);
            repair = true;
            self.state.completed.clear();
            Step::Checks
        } else if installed {
            Step::Link
        } else {
            let (disk, memory_note) = self.before_installing();
            self.show(ToPage::Welcome {
                disk,
                memory_note,
                already_set_up: false,
                dev_build: idleo_release::keys::DEV_BUILD,
                unfinished: false,
                demo: false,
                unsigned: !self.config.code_signed,
            });
            self.wait_for(&FromPage::SetUp).await?;
            self.click(reasons::CLICK_SET_UP);
            self.first_incomplete()
        };
        // Repairing from the middle needs the release's manifest, which only the first step fetches.
        if matches!(first, Step::Install | Step::Distro) && self.latest.is_none() {
            self.fetch_release().await?;
        }
        let mut started = false;
        for step in Step::ALL {
            if step == first {
                started = true;
            }
            if !started || (repair && step == Step::Link) {
                continue;
            }
            self.run_step(step).await?;
        }
        self.show(ToPage::Done { pending: self.pending_listing(), report_problem: self.dev_report_problem() });
        Ok(Ending::Done { pending: self.pending_listing() })
    }

    fn first_incomplete(&self) -> Step {
        Step::ALL.into_iter().find(|step| !self.state.completed.contains(step)).unwrap_or(Step::Start)
    }

    fn pending_listing(&self) -> bool {
        self.listed != Some(LinkState::Active)
    }

    async fn wait_for(&mut self, wanted: &FromPage) -> Result<(), Stop> {
        loop {
            if &self.next_event().await? == wanted {
                return Ok(());
            }
        }
    }

    async fn run_step(&mut self, step: Step) -> Result<(), Stop> {
        self.current = Some(step);
        self.detail = None;
        self.reason = None;
        self.failure = None;
        self.reported = false;
        self.show_progress();
        self.measure(step.name(), "started", None, None);
        self.log.step_started(step.name());
        let started = Instant::now();
        let result = match step {
            Step::Checks => self.checks().await,
            Step::Wsl => self.wsl().await,
            Step::Download => self.download().await,
            Step::Install => self.install().await,
            Step::Distro => self.distro().await,
            Step::SelfTest => self.self_test().await,
            Step::Link => self.link().await,
            Step::Start => self.start().await,
        };
        match &result {
            Ok(()) => {
                self.log.step_ended(step.name(), "passed", started.elapsed(), None);
                self.measure(step.name(), "passed", None, Some(started.elapsed()));
                if !self.state.completed.contains(&step) {
                    self.state.completed.push(step);
                }
                self.save();
            }
            Err(Stop::Ending(Ending::Restarting | Ending::Later)) => {
                self.log.step_ended(step.name(), "paused", started.elapsed(), None);
            }
            Err(Stop::Ending(_)) => {
                self.failed = Some(step);
                let reason = self.reason.take();
                let words = self.failure.take();
                let why = [reason.clone(), words.clone()].into_iter().flatten().collect::<Vec<_>>().join(": ");
                self.log.step_ended(
                    step.name(),
                    "failed",
                    started.elapsed(),
                    Some(&why).filter(|why| !why.is_empty()).map(String::as_str),
                );
                // A self-test reports each failed check on its own; the step's own line would say the same twice.
                if !std::mem::take(&mut self.reported) {
                    self.measure_detail(step.name(), "failed", reason, words.as_deref(), Some(started.elapsed()));
                }
            }
        }
        self.flush().await;
        result
    }
}

/// The checks, WSL and the download.
impl<S: System> Engine<'_, S> {
    async fn checks(&mut self) -> Result<(), Stop> {
        self.fetch_release().await?;
        // Laptops that can't host, said at once and kindly, before anything is downloaded or turned on.
        if self.system.is_arm() {
            self.fail(reasons::ARM_LAPTOP, "an ARM processor");
            return self.final_screen(Problem::ArmLaptop).await;
        }
        if self.system.is_s_mode() {
            self.fail(reasons::WINDOWS_S_MODE, "Windows is in S mode");
            return self.final_screen(Problem::WindowsSMode).await;
        }
        if paths::kept_elsewhere(self.system.layout().data(), &self.system.synced_folders()) {
            self.fail(reasons::APP_FOLDER_ELSEWHERE, "the app folder is on a network share or inside OneDrive");
            return self.final_screen(Problem::AppFolderElsewhere).await;
        }
        if let Some(user) = install::another_account(self.system) {
            self.fail(reasons::ANOTHER_ACCOUNT, "another Windows account hosts on this laptop");
            let facts = Facts { other_account: user, ..self.facts() };
            return self.final_screen_saying(Problem::AnotherAccount, &facts).await;
        }
        // Windows and the driver must have the security fixes a renter's job must not run without (ADR 0092): the app's own list,
        // raised by the newest signed one IdleO has.
        let minimums = self.minimums();
        self.windows_is_current(minimums.clone()).await?;
        // NVML answers with no cards, or not at all, when there is no NVIDIA card or no NVIDIA driver: the person is sent to
        // NVIDIA's driver page, and setup carries on by itself when a card shows. A card that can't host is final.
        let seen = self.system.gpus();
        if seen.as_ref().map_or(true, Vec::is_empty) && !self.system.nvidia_card() {
            self.fail(reasons::NO_NVIDIA_CARD, "no NVIDIA card among Windows' display adapters");
            return self.final_screen(Problem::NoNvidiaCard).await;
        }
        if seen.as_ref().map_or(true, Vec::is_empty) {
            self.fail(
                reasons::NO_NVIDIA_GPU,
                seen.err().map_or_else(|| "no NVIDIA GPU found".to_owned(), |e| format!("NVML: {e}")),
            );
            let system = self.system;
            self.fix(Problem::NoNvidiaGpu, move || system.gpus().is_ok_and(|gpus| !gpus.is_empty())).await?;
        }
        let mut all = self.system.gpus().unwrap_or_default();
        if let Some((refused, card)) = refusal(&all) {
            let names = all
                .iter()
                .map(|gpu| format!("{} ({} MB, CUDA {})", gpu.name, gpu.vram_mb, gpu.compute_capability))
                .collect::<Vec<_>>();
            let (reason, problem) = match refused {
                Standing::TooOld => (reasons::CARD_TOO_OLD, Problem::CardTooOld),
                Standing::TooSmall => (reasons::CARD_TOO_SMALL, Problem::CardTooSmall),
                Standing::Unreadable | Standing::Counts => (reasons::CARD_UNREADABLE, Problem::CardUnreadable),
            };
            self.fail(reason, format!("found {}", names.join(", ")));
            let facts = Facts { card: card.name, card_mb: card.vram_mb, driver: card.driver, ..self.facts() };
            if problem.is_final() {
                return self.final_screen_saying(problem, &facts).await;
            }
            let system = self.system;
            self.fix_saying(problem, &facts, move || !counting(&system.gpus().unwrap_or_default()).is_empty()).await?;
            all = self.system.gpus().unwrap_or_default();
        }
        self.gpus = counting(&all);
        let driver_current = move |gpus: &[Gpu]| {
            !gpus.is_empty() && gpus.iter().all(|gpu| minimums.driver(&gpu.driver, &gpu.name).is_current())
        };
        if !driver_current(&self.gpus) {
            let driver = self.gpus.first().map(|gpu| gpu.driver.clone()).unwrap_or_default();
            self.fail(
                reasons::driver_too_old(&driver),
                format!("NVIDIA driver {driver} is missing security fixes; this needs a newer one"),
            );
            let system = self.system;
            self.fix(Problem::DriverTooOld, move || driver_current(&counting(&system.gpus().unwrap_or_default())))
                .await?;
            self.gpus = counting(&self.system.gpus().unwrap_or_default());
        }
        if !self.system.virtualization_enabled() {
            self.fail(reasons::VIRTUALIZATION_OFF, "virtualization is off in the firmware");
            let system = self.system;
            self.fix(Problem::VirtualizationOff, move || system.virtualization_enabled()).await?;
        }
        if self.system.wslconfig().is_some_and(|text| wsl::is_mirrored(&text)) {
            self.fail(reasons::MIRRORED_NETWORK, ".wslconfig sets networkingMode=mirrored");
            let system = self.system;
            self.fix(Problem::MirroredNetwork, move || !system.wslconfig().is_some_and(|text| wsl::is_mirrored(&text)))
                .await?;
        }
        let free_gb = self.system.free_disk_bytes().unwrap_or(0) / 1_000_000_000;
        if free_gb < NEEDED_FREE_GB {
            self.fail(reasons::disk(free_gb), format!("{free_gb} GB free; {NEEDED_FREE_GB} GB needed"));
            let system = self.system;
            self.fix(Problem::NotEnoughDisk, move || {
                system.free_disk_bytes().unwrap_or(0) / 1_000_000_000 >= NEEDED_FREE_GB
            })
            .await?;
        }
        // On battery: asked to plug in, and setup carries on the moment it is. (IdleO itself only hosts on mains power.)
        if self.system.on_battery() {
            self.measure("plugged_in", "failed", Some(reasons::ON_BATTERY.to_owned()), None);
            let system = self.system;
            self.fix(Problem::OnBattery, move || !system.on_battery()).await?;
        }
        Ok(())
    }

    /// Windows is new enough for this release and has its security fixes; if not, setup waits for Windows Update.
    async fn windows_is_current(&mut self, minimums: Minimums) -> Result<(), Stop> {
        let oldest_build = self.latest.as_ref().map_or(19_045, |(_, manifest)| manifest.min_windows_build);
        let version = minimums.version().to_owned();
        let current = move |found: &Result<WindowsVersion, String>| {
            found.as_ref().is_ok_and(|windows| {
                windows.build >= oldest_build
                    && minimums.windows(windows, time::OffsetDateTime::now_utc().date()).is_current()
            })
        };
        let system = self.system;
        let windows = system.windows_version();
        let build = windows.as_ref().map_or(0, |windows| windows.build);
        self.windows_build = Some(build);
        if current(&windows) {
            return Ok(());
        }
        let found = windows.map_or_else(|e| format!("couldn't be read ({e})"), |windows| windows.to_string());
        self.fail(
            reasons::windows_build(build),
            format!("Windows {found} doesn't have the security fixes this needs (minimums of {version})"),
        );
        self.fix(Problem::WindowsTooOld, move || current(&system.windows_version())).await
    }

    /// The minimums Windows and the driver are held to (ADR 0092). A signed list that doesn't verify changes nothing: the app's
    /// own stands.
    fn minimums(&self) -> Minimums {
        let own = Minimums::built_in();
        let signed = self.latest.as_ref().and_then(|(latest, _)| latest.minimums.as_ref()).zip(self.key);
        let Some(((list, signature), key)) = signed else { return own.clone() };
        match Minimums::verify(list, signature, &key) {
            Ok(newer) => own.raised_by(&newer),
            Err(e) => {
                self.log.line(&format!("IdleO's minimums for Windows and the driver weren't used: {e}"));
                own.clone()
            }
        }
    }

    /// The latest release, its manifest checked against the release key. IdleO unreachable: retried by itself, then a screen.
    async fn fetch_release(&mut self) -> Result<(), Stop> {
        loop {
            match self.system.latest().await {
                Ok(latest) => {
                    self.network_failures = 0;
                    let verified = match self.key {
                        Some(key) => manifest::verify(&latest.manifest, &latest.signature, &key),
                        None => Err(manifest::ManifestError::NoKey),
                    };
                    let wrong =
                        latest.server_time.and_then(|server| clock::off_by(time::OffsetDateTime::now_utc(), server));
                    if let Some(off) = wrong {
                        self.fail(
                            reasons::CLOCK_WRONG,
                            format!("this laptop's clock is {} minutes from IdleO's", off.as_secs() / 60),
                        );
                        self.clock_wrong().await?;
                        continue;
                    }
                    self.clock_fixed();
                    return match verified {
                        Ok(manifest) => {
                            self.latest = Some((latest, manifest));
                            Ok(())
                        }
                        Err(e) => {
                            self.fail(reasons::MANIFEST_INVALID, e);
                            self.something_didnt_pass().await
                        }
                    };
                }
                Err(e) if clock::in_error(&e) => {
                    self.fail(reasons::CLOCK_WRONG, e);
                    self.clock_wrong().await?;
                }
                Err(e) => {
                    self.fail(if self.system.proxy_configured() { reasons::PROXY } else { reasons::UNREACHABLE }, e);
                    self.network_down().await?;
                }
            }
        }
    }

    /// The clock is wrong: its screen (once), whose button opens Windows' time settings; then setup asks IdleO again after
    /// [`RECHECK_EVERY`], or at once on the button, and carries on when IdleO's time and the clock agree.
    async fn clock_wrong(&mut self) -> Result<(), Stop> {
        if !self.clock_shown {
            self.clock_shown = true;
            let facts = self.facts();
            self.show_fix(Problem::ClockWrong, &facts, false);
            self.flush().await;
        }
        tokio::select! {
            event = self.events.recv() => match event {
                Some(FromPage::Fix) => {
                    self.click(&reasons::fix(Problem::ClockWrong.name()));
                    if let Some(address) = Problem::ClockWrong.address() {
                        self.system.open_url(address);
                    }
                }
                Some(FromPage::Diagnostics) => self.diagnostics(),
                Some(FromPage::ShowDiagnostics) => self.show_diagnostics(),
                Some(FromPage::ConfirmClose) | None => return Err(Ending::Undo.into()),
                Some(_) => {}
            },
            () = tokio::time::sleep(RECHECK_EVERY) => {}
        }
        Ok(())
    }

    /// The clock agrees with IdleO's again, after its screen was shown.
    fn clock_fixed(&mut self) {
        if std::mem::take(&mut self.clock_shown) {
            self.measure(Step::Checks.name(), "fixed", Some(reasons::fix(Problem::ClockWrong.name())), None);
            self.reason = None;
            self.failure = None;
            self.show_progress();
        }
    }

    /// The connection failed. The first [`AUTO_RETRIES`] times setup says so under the step and tries again after 2, 4 and 8
    /// seconds; then it asks the person to check theirs. Either way the caller tries again once this returns.
    async fn network_down(&mut self) -> Result<(), Stop> {
        self.network_failures += 1;
        if self.network_failures <= AUTO_RETRIES {
            let wait = Duration::from_secs(1 << self.network_failures);
            self.detail = Some(format!("Connection lost · trying again in {} s", wait.as_secs()));
            self.show_progress();
            let until = Instant::now() + wait;
            loop {
                tokio::select! {
                    () = tokio::time::sleep_until(until) => break,
                    event = self.events.recv() => {
                        // Only closing the window cuts the wait short; anything else the page says now is for a screen that
                        // isn't showing.
                        if matches!(event, Some(FromPage::ConfirmClose) | None) {
                            return Err(Ending::Undo.into());
                        }
                    }
                }
            }
            self.detail = None;
            return Ok(());
        }
        // The person is asked: the failure is worth knowing about, with what Windows said and whether a proxy is set.
        if let Some(step) = self.current {
            let (reason, words) = (self.reason.clone(), self.failure.clone());
            self.measure_detail(step.name(), "failed", reason, words.as_deref(), None);
        }
        let facts = self.facts();
        self.show_fix(Problem::CantReachIdleo, &facts, false);
        self.flush().await;
        loop {
            match self.next_event().await? {
                FromPage::Fix | FromPage::TryAgain => break,
                _ => {}
            }
        }
        self.click(reasons::CLICK_TRY_AGAIN);
        self.network_failures = 0;
        self.show_progress();
        Ok(())
    }

    /// "Something didn't pass": the report reaches us, the laptop stays unlisted, and setup undoes what it did. A
    /// development build also offers to keep what's installed, so the failure can be looked at on the laptop.
    async fn something_didnt_pass(&mut self) -> Result<(), Stop> {
        let keep = self.dev_build;
        let facts = self.facts();
        self.show_fix(Problem::SomethingDidntPass, &facts, keep);
        self.flush().await;
        loop {
            match self.next_event().await? {
                FromPage::Fix => return Err(Ending::Undo.into()),
                // A release build never offers it, and ignores a page that asks anyway.
                FromPage::Keep if keep => {
                    self.click(reasons::CLICK_KEEP);
                    return Err(Ending::Kept.into());
                }
                _ => {}
            }
        }
    }

    /// A laptop that can't host: the plain screen, its one button (OK), and everything is undone.
    async fn final_screen(&mut self, problem: Problem) -> Result<(), Stop> {
        let facts = self.facts();
        self.final_screen_saying(problem, &facts).await
    }

    /// [`Self::final_screen`], with facts of its own for the words.
    async fn final_screen_saying(&mut self, problem: Problem, facts: &Facts) -> Result<(), Stop> {
        self.show_fix(problem, facts, false);
        self.flush().await;
        self.wait_for(&FromPage::Fix).await?;
        self.click(&reasons::fix(problem.name()));
        Err(Ending::Undo.into())
    }

    fn show_fix(&mut self, problem: Problem, facts: &Facts, keep: bool) {
        let (title, text) = problem.words(facts);
        self.show(ToPage::Fix {
            problem,
            title,
            text,
            button: problem.button().to_owned(),
            rechecking: problem.rechecks(),
            keep,
            help: problem.help().map(str::to_owned),
        });
    }

    /// A fix screen: its button opens the page that fixes it (or checks again at once, where there's nowhere to go), and every
    /// 10 seconds setup checks again by itself, carrying on the moment it passes.
    async fn fix(&mut self, problem: Problem, recheck: impl Fn() -> bool) -> Result<(), Stop> {
        let facts = self.facts();
        self.fix_saying(problem, &facts, recheck).await
    }

    /// [`Self::fix`], with facts of its own for the words.
    async fn fix_saying(&mut self, problem: Problem, facts: &Facts, recheck: impl Fn() -> bool) -> Result<(), Stop> {
        self.show_fix(problem, facts, false);
        self.flush().await;
        let help = (problem == Problem::VirtualizationOff).then(|| {
            format!("{}/help/virtualization/{}/", self.config.site_url.trim_end_matches('/'), self.system.maker())
        });
        loop {
            let passed = tokio::select! {
                event = self.events.recv() => match event {
                    Some(FromPage::Fix) => {
                        self.click(&reasons::fix(problem.name()));
                        if let Some(address) = problem.address() {
                            self.system.open_url(address);
                        }
                        // Where there is nowhere to go ("Check again"), the button is the check.
                        problem.address().is_none() && recheck()
                    }
                    Some(FromPage::Help) => {
                        self.click(reasons::CLICK_HELP);
                        if let Some(url) = &help {
                            self.system.open_url(url);
                        }
                        false
                    }
                    Some(FromPage::Diagnostics) => {
                        self.diagnostics();
                        false
                    }
                    Some(FromPage::ShowDiagnostics) => {
                        self.show_diagnostics();
                        false
                    }
                    Some(FromPage::ConfirmClose) | None => return Err(Ending::Undo.into()),
                    Some(_) => false,
                },
                () = tokio::time::sleep(RECHECK_EVERY) => recheck(),
            };
            if passed {
                self.measure(Step::Checks.name(), "fixed", Some(reasons::fix(problem.name())), None);
                self.reason = None;
                self.failure = None;
                self.show_progress();
                return Ok(());
            }
        }
    }

    async fn wsl(&mut self) -> Result<(), Stop> {
        let wsl = self.wsl_tool();
        match wsl.state() {
            WslState::Ready(_) | WslState::TooOld(_) => {}
            WslState::Missing => {
                // An update waiting for a restart can make turning WSL on fail, so the restart comes first.
                if self.system.restart_pending() {
                    self.measure(Step::Wsl.name(), "failed", Some(reasons::RESTART_PENDING.to_owned()), None);
                    return self.restart(true).await;
                }
                loop {
                    self.ask_permission().await?;
                    self.detail = Some("Windows will ask for permission".to_owned());
                    self.show_progress();
                    match wsl.install() {
                        Ok(false) => break,
                        Ok(true) => return self.restart(false).await,
                        // "No" to the prompt, or no administrator to hand: explained again, and asked again.
                        Err(e) if wsl::declined(&e.to_string()) => {
                            self.fail(reasons::PERMISSION_DECLINED, e);
                            self.permission_told = false;
                        }
                        Err(e) => {
                            self.fail(reasons::WSL_INSTALL, e);
                            return self.something_didnt_pass().await;
                        }
                    }
                }
            }
            WslState::NeedsRestart => return self.restart(false).await,
        }
        if old_linux(&wsl).is_some() {
            self.ask_permission().await?;
            self.detail = Some("Updating WSL".to_owned());
            self.show_progress();
            let updated = wsl.update();
            // Windows Update brings the same WSL where the Store's update is turned off or can't get through.
            if let Some(found) = old_linux(&wsl) {
                let words = updated.err().map_or_else(|| found.clone(), |e| format!("{found}; {e}"));
                self.fail(reasons::LINUX_TOO_OLD, words);
                let (system, log) = (self.system, self.log.clone());
                self.fix(Problem::LinuxTooOld, move || {
                    old_linux(&Wsl::new(LoggingRunner::new(system.wsl_runner(), log.clone()))).is_none()
                })
                .await?;
            }
        }
        self.other_linux_apps(&wsl).await
    }

    /// The owner's other Linux apps share Windows' one Linux kernel with ours (ADR 0081): said once, in plain words, and what was
    /// said is kept in the agent's folder, so a repair only says it again for a new one.
    async fn other_linux_apps(&mut self, wsl: &Wsl<LoggingRunner<'_>>) -> Result<(), Stop> {
        let Ok(names) = wsl.others() else { return Ok(()) };
        let dir = self.system.layout().agent_dir();
        let mut known = OtherLinux { names, ..OtherLinux::load(&dir) };
        if known.untold() {
            let facts = Facts { other_linux: known.names.clone(), ..self.facts() };
            self.show_fix(Problem::OtherLinuxApps, &facts, false);
            self.flush().await;
            self.wait_for(&FromPage::Fix).await?;
            self.click(&reasons::fix(Problem::OtherLinuxApps.name()));
            known.told.clone_from(&known.names);
            self.show_progress();
        }
        if let Err(e) = known.save(&dir) {
            self.log.line(&format!("the other Linux apps couldn't be noted: {e}"));
        }
        Ok(())
    }

    /// Windows' prompt for an administrator, explained before it comes: once a run, and again after a "no".
    async fn ask_permission(&mut self) -> Result<(), Stop> {
        if self.permission_told {
            return Ok(());
        }
        let facts = self.facts();
        self.show_fix(Problem::AdminPermission, &facts, false);
        self.flush().await;
        self.wait_for(&FromPage::Fix).await?;
        self.click(&reasons::fix(Problem::AdminPermission.name()));
        self.permission_told = true;
        self.show_progress();
        Ok(())
    }

    /// A screen whose button checks again: the self-test is run again when it's pressed.
    async fn check_again(&mut self, problem: Problem) -> Result<(), Stop> {
        let facts = self.facts();
        self.show_fix(problem, &facts, false);
        self.flush().await;
        self.wait_for(&FromPage::Fix).await?;
        self.click(&reasons::fix(problem.name()));
        self.detail = Some("Checking again".to_owned());
        self.show_progress();
        Ok(())
    }

    /// Windows needs one restart, to finish turning WSL on or, first, to finish an update that waits for one: a copy of
    /// setup and a RunOnce entry carry it on after.
    async fn restart(&mut self, update_waiting: bool) -> Result<(), Stop> {
        let copy = self.system.layout().setup_dir().join(paths::exe(paths::SETUP_EXE));
        if let Err(e) = self.system.copy_self(&copy) {
            tracing::warn!(error = %e, "setup couldn't copy itself; the Downloads copy carries on after the restart");
        }
        let _ = self.system.registry().set(RUNONCE_KEY, RUNONCE_VALUE, &Value::Text(install::resume_command(&copy)));
        self.show(ToPage::Restart { update_waiting });
        self.flush().await;
        loop {
            match self.next_event().await? {
                FromPage::RestartNow => {
                    self.click(reasons::CLICK_RESTART_NOW);
                    self.flush().await;
                    if let Err(e) = self.system.restart_windows() {
                        tracing::warn!(error = %e, "Windows couldn't be restarted from setup");
                    }
                    return Err(Ending::Restarting.into());
                }
                FromPage::Later => return Err(Ending::Later.into()),
                _ => {}
            }
        }
    }

    async fn download(&mut self) -> Result<(), Stop> {
        if self.latest.is_none() {
            self.fetch_release().await?;
        }
        let Some((latest, manifest)) = self.latest.clone() else { return Err(Ending::Undo.into()) };
        let updates = self.system.layout().updates();
        let app = updates.join(file_name(&manifest.app.file));
        let tarball = updates.join(file_name(&manifest.distro.file));
        let total = manifest.app.size + manifest.distro.size;
        // A metered connection: how much is still to come, said once before any of it.
        let left: u64 = [(&app, manifest.app.size), (&tarball, manifest.distro.size)]
            .iter()
            .filter(|(file, _)| !file.exists())
            .map(|(_, size)| size)
            .sum();
        if left > 0 && !self.metered_told && self.system.metered() {
            self.tell_metered(left).await?;
        }
        loop {
            let mut shown_mb = u64::MAX;
            let mut done_before = 0;
            let mut result = Ok(());
            let began = Instant::now();
            let mut blocked: Option<String> = None;
            for (url, dest, artifact) in [
                (latest.app_url.clone(), app.clone(), manifest.app.clone()),
                (latest.distro_url.clone(), tarball.clone(), manifest.distro.artifact()),
            ] {
                // The download reports its bytes through a channel; the page is told here, in MB, with how long is left.
                let (sender, mut received) = mpsc::unbounded_channel::<u64>();
                let mut progress = move |have: u64, _: u64| {
                    let _ = sender.send(have);
                };
                let downloading = self.system.download(&url, &dest, &artifact, &mut progress);
                tokio::pin!(downloading);
                let completed = self.state.completed.clone();
                let outcome = loop {
                    tokio::select! {
                        biased;
                        outcome = &mut downloading => break outcome,
                        Some(have) = received.recv() => {
                            let done = done_before + have;
                            let mb = done / 1_000_000;
                            if mb != shown_mb {
                                shown_mb = mb;
                                let left = time_left(done, total, began.elapsed()).map(|left| format!(" · {left}")).unwrap_or_default();
                                (self.page)(download_screen(
                                    &completed,
                                    &format!("Downloading · {mb} of {} MB{left}", total / 1_000_000),
                                    done,
                                    total,
                                ));
                            }
                        }
                    }
                };
                // An antivirus that quarantines a file takes it from under us: it's gone though the download said it was whole.
                let vanished = outcome.is_ok() && !dest.exists();
                done_before += artifact.size;
                match outcome {
                    Err(DownloadError::Download(e)) if looks_like_antivirus(&e) => {
                        blocked = Some(file_name(&artifact.file));
                        result = Err(DownloadError::Download(e));
                        break;
                    }
                    Ok(()) if vanished => {
                        blocked = Some(file_name(&artifact.file));
                        result =
                            Err(DownloadError::Download("the file was removed after it was downloaded".to_owned()));
                        break;
                    }
                    Err(e) => {
                        result = Err(e);
                        break;
                    }
                    Ok(()) => {}
                }
            }
            match result {
                Ok(()) => {
                    self.network_failures = 0;
                    return Ok(());
                }
                Err(DownloadError::Verify(e)) => {
                    let _ = std::fs::remove_dir_all(&updates);
                    self.fail(reasons::DOWNLOAD_VERIFY, e);
                    return self.something_didnt_pass().await;
                }
                Err(DownloadError::Download(e)) => {
                    if let Some(file) = blocked {
                        self.fail(reasons::ANTIVIRUS_BLOCKED, format!("{file}: {e}"));
                        self.antivirus(&file).await?;
                    } else {
                        self.fail(reasons::DOWNLOAD, e);
                        self.network_down().await?;
                    }
                }
            }
        }
    }

    /// A metered connection: how much is still to come (`left` bytes), said once before any of it.
    async fn tell_metered(&mut self, left: u64) -> Result<(), Stop> {
        self.measure(Step::Download.name(), "started", Some(reasons::METERED.to_owned()), None);
        let facts = Facts { download_gb: left.div_ceil(1_000_000_000), ..self.facts() };
        self.show_fix(Problem::Metered, &facts, false);
        self.flush().await;
        self.wait_for(&FromPage::Fix).await?;
        self.click(&reasons::fix(Problem::Metered.name()));
        self.metered_told = true;
        self.show_progress();
        Ok(())
    }

    /// An antivirus took a file: which one, and what to allow. "Try again" starts the step again (a download resumes).
    async fn antivirus(&mut self, file: &str) -> Result<(), Stop> {
        let facts = Facts { file: file.to_owned(), ..self.facts() };
        self.show_fix(Problem::AntivirusBlocked, &facts, false);
        self.flush().await;
        loop {
            match self.next_event().await? {
                FromPage::Fix | FromPage::TryAgain => break,
                _ => {}
            }
        }
        self.click(reasons::CLICK_TRY_AGAIN);
        self.show_progress();
        Ok(())
    }
}

/// Installing, the distro, the self-test, the link and the start.
impl<S: System> Engine<'_, S> {
    async fn install(&mut self) -> Result<(), Stop> {
        let Some((_, manifest)) = self.latest.clone() else { return Err(Ending::Undo.into()) };
        let layout = self.system.layout().clone();
        let apps = Apps::new(layout.clone());
        let zip = layout.updates().join(file_name(&manifest.app.file));
        loop {
            let result = (|| -> Result<(), String> {
                std::fs::create_dir_all(layout.programs()).map_err(|e| e.to_string())?;
                let installed = apps.current().as_deref() == Some(manifest.version.as_str())
                    && paths::PROGRAMS.iter().all(|program| apps.program(&manifest.version, program).exists());
                if !installed {
                    apps.install_zip(&zip, &manifest.version).map_err(|e| e.to_string())?;
                }
                // The launcher may be running already (a repair): then it stays as it is.
                let launcher = apps.program(&manifest.version, paths::LAUNCHER_EXE);
                if !layout.launcher().exists() {
                    std::fs::copy(&launcher, layout.launcher()).map_err(|e| e.to_string())?;
                }
                apps.set_current(&manifest.version).map_err(|e| e.to_string())?;
                let size_kb = folder_size(&layout.app_dir(&manifest.version)) / 1024;
                install::register(self.system, &manifest.version, u32::try_from(size_kb).unwrap_or(u32::MAX))
                    .map_err(|e| e.to_string())?;
                install::claim(self.system, &self.identity.user).map_err(|e| e.to_string())?;
                self.write_agent_files().map_err(|e| e.to_string())?;
                let _ = std::fs::remove_file(&zip);
                Ok(())
            })();
            match result {
                Ok(()) => return Ok(()),
                // An antivirus that deletes or locks what was just unpacked: which file, then try again.
                Err(e) if looks_like_antivirus(&e) => {
                    let file = e.rsplit(['\\', '/']).next().unwrap_or("a file").trim().to_owned();
                    self.fail(reasons::ANTIVIRUS_BLOCKED, &e);
                    let file = if file.is_empty() || file.len() > 80 { file_name(&manifest.app.file) } else { file };
                    self.antivirus(&file).await?;
                }
                Err(e) => {
                    self.fail(reasons::INSTALL, e);
                    return Err(Ending::Undo.into());
                }
            }
        }
    }

    /// `agent.toml` and the root it trusts.
    fn write_agent_files(&self) -> std::io::Result<()> {
        let dir = self.system.layout().agent_dir();
        std::fs::create_dir_all(&dir)?;
        std::fs::write(dir.join("ca-root.pem"), &self.config.ca_root_pem)?;
        let text = format!(
            "# Written by IdleO's setup. The agent's own settings are in settings.toml.\n\
             api_url = \"{}\"\nhost_url = \"{}\"\nsite_url = \"{}\"\nca_root = \"ca-root.pem\"\ndata_dir = \".\"\n\n[control_plane]\nhost = \"{}\"\nport = {}\n",
            self.config.api_url,
            self.config.host_url,
            self.config.site_url,
            self.config.control_plane_host,
            self.config.control_plane_port
        );
        std::fs::write(dir.join("agent.toml"), text)?;
        // The disk limit setup picked, or the one chosen on its first screen; an owner's own setting is left as it is.
        if !idleo_agent::settings::path(&dir).exists() {
            let mut settings = HostSettings::default();
            settings.limits.max_disk_gb = self
                .state
                .disk_gb
                .unwrap_or_else(|| Limits::default_disk_gb(self.system.free_disk_bytes().unwrap_or(0)));
            idleo_agent::settings::save(&dir, &settings).map_err(std::io::Error::other)?;
        }
        Ok(())
    }

    async fn distro(&mut self) -> Result<(), Stop> {
        let Some((_, manifest)) = self.latest.clone() else { return Err(Ending::Undo.into()) };
        let layout = self.system.layout().clone();
        let name = manifest.distro_name();
        let wsl = self.wsl_tool();
        let tarball = layout.updates().join(file_name(&manifest.distro.file));
        let registered = wsl.ours().is_ok_and(|ours| ours.contains(&name));
        if !registered && let Err(e) = wsl.import(&name, &layout.wsl_dir(&manifest.distro.version), &tarball) {
            self.fail(reasons::DISTRO_IMPORT, e);
            return self.something_didnt_pass().await;
        }
        // A development build tells its runner where the development registry is; a release distribution carries no such file.
        if self.dev_build
            && let Some(registry) = self.config.registry.clone()
        {
            let script =
                format!("mkdir -p /etc/idleo && printf 'registry=%s\\n' '{registry}' > /etc/idleo/development");
            match wsl.exec(&name, "sh", &["-c", &script]) {
                Ok(output) if output.ok() => {
                    self.log.line(&format!("told the runner the development registry is {registry}"));
                }
                Ok(output) => {
                    self.log.line(&format!("the development registry couldn't be written: {}", output.text().trim()));
                }
                Err(e) => self.log.line(&format!("the development registry couldn't be written: {e}")),
            }
        }
        let distro_file = layout.data().join("distro");
        let _ = std::fs::write(distro_file, format!("{}\n", manifest.distro.version));
        let _ = std::fs::remove_file(&tarball);
        Ok(())
    }

    async fn self_test(&mut self) -> Result<(), Stop> {
        let layout = self.system.layout().clone();
        let apps = Apps::new(layout.clone());
        let Some(version) = apps.current() else { return Err(Ending::Undo.into()) };
        let distro = std::fs::read_to_string(layout.data().join("distro")).unwrap_or_default().trim().to_owned();
        let agent = apps.program(&version, paths::AGENT_EXE);
        // A development build also asks for facts about the laptop, which never make the test fail.
        let request = self.dev_build.then(|| FactsRequest { storage: self.storage_address() });
        let facts_flag = if request.is_some() { " --facts" } else { "" };
        loop {
            self.log.line(&format!("ran `{} self-test --json --distro {distro}{facts_flag}`", agent.display()));
            match self.system.self_test(&agent, &distro, request.as_ref()) {
                Ok(report) => {
                    self.log.block("self-test answered:", &serde_json::to_string_pretty(&report).unwrap_or_default());
                    self.report_facts(&report.facts);
                    // Two failures the person can fix, each with its screen and the self-test run again on the button: the card
                    // Windows sees is missing in Linux, or Linux is offline while Windows (which just reached IdleO) isn't.
                    let hidden = report.checks.iter().find(|check| check.name == "gpu_visible" && !check.passed);
                    let offline = report.passed && idleo_agent::self_test::distribution_offline(&report);
                    if hidden.is_some() || offline {
                        let (problem, reason) = if hidden.is_some() {
                            (Problem::GpuNotInLinux, reasons::GPU_NOT_IN_LINUX)
                        } else {
                            (Problem::LinuxOffline, reasons::LINUX_OFFLINE)
                        };
                        let words = hidden.map_or_else(
                            || "the distribution can't reach the internet".to_owned(),
                            |check| check.detail.clone(),
                        );
                        self.measure_detail(
                            Step::SelfTest.name(),
                            "failed",
                            Some(reason.to_owned()),
                            Some(&words),
                            None,
                        );
                        self.check_again(problem).await?;
                        continue;
                    }
                    if report.passed {
                        self.detail = Some(format!("{} checks passed", report.checks.len()));
                        self.show_progress();
                        return Ok(());
                    }
                    // Each failed check is its own measurement, with what it found and how long it took.
                    let mut first = None;
                    for check in report.checks.iter().filter(|check| !check.passed) {
                        let reason = reasons::check(&check.name);
                        let words = format!("{} (took {} ms)", check.detail, check.took_ms);
                        self.measure_detail(
                            Step::SelfTest.name(),
                            "failed",
                            Some(reason.clone()),
                            Some(&words),
                            Some(Duration::from_millis(check.took_ms)),
                        );
                        first.get_or_insert((reason, words));
                    }
                    self.reported = true;
                    let (reason, words) =
                        first.unwrap_or_else(|| (reasons::SELF_TEST_RUN.to_owned(), "failed".to_owned()));
                    self.fail(reason, words);
                    return self.something_didnt_pass().await;
                }
                Err(e) => {
                    self.fail(reasons::SELF_TEST_RUN, e);
                    return self.something_didnt_pass().await;
                }
            }
        }
    }

    /// Where our storage is, as `host:port`, from the release's download link: the self-test checks the distribution
    /// can reach it.
    fn storage_address(&self) -> Option<String> {
        self.latest.as_ref().and_then(|(latest, _)| host_and_port(&latest.app_url))
    }

    /// The facts a development build's self-test found, as two measurements (the laptop; what the distribution can
    /// reach), each `name: value` a line, scrubbed like every detail. Facts, not results: a blocked LAN is expected.
    fn report_facts(&mut self, facts: &[idleo_agent::facts::Fact]) {
        for (reason, network) in [(reasons::FACTS_SYSTEM, false), (reasons::FACTS_NETWORK, true)] {
            let text = facts
                .iter()
                .filter(|fact| fact.name.starts_with("reach_") == network)
                .map(|fact| format!("{}: {}", fact.name, fact.value.chars().take(280).collect::<String>()))
                .collect::<Vec<_>>()
                .join("\n");
            if !text.is_empty() {
                self.measure_detail(FACTS_STEP, "passed", Some(reason.to_owned()), Some(&text), None);
            }
        }
    }

    async fn link(&mut self) -> Result<(), Stop> {
        if self.system.linked() {
            return Ok(());
        }
        if self.gpus.is_empty() {
            self.gpus = counting(&self.system.gpus().unwrap_or_default());
        }
        let machine_name = idleo_agent::link::local_machine_name();
        loop {
            let approve_url: std::cell::RefCell<Option<String>> = std::cell::RefCell::new(None);
            let outcome = {
                let system = self.system;
                let gpus = self.gpus.clone();
                let page = &mut *self.page;
                let events = &mut *self.events;
                let install_id = self.state.install_id;
                let mut progress = |step: Progress| {
                    if let Progress::ApproveAt { url, .. } = step {
                        system.open_url(&url);
                        page(ToPage::Approve {
                            machine_name: machine_name.clone(),
                            short_url: url.trim_start_matches("https://").trim_start_matches("http://").to_owned(),
                            url: url.clone(),
                        });
                        *approve_url.borrow_mut() = Some(url);
                    }
                };
                let linking = system.link(install_id, &gpus, &mut progress);
                tokio::pin!(linking);
                loop {
                    tokio::select! {
                        // The link first: its answer, once there, wins over anything the page says at the same moment.
                        biased;
                        outcome = &mut linking => break Some(outcome),
                        event = events.recv() => match event {
                            Some(FromPage::OpenAgain) => {
                                if let Some(url) = approve_url.borrow().as_deref() {
                                    system.open_url(url);
                                }
                            }
                            Some(FromPage::ConfirmClose) | None => break None,
                            Some(_) => {}
                        },
                    }
                }
            };
            let Some(outcome) = outcome else { return Err(Ending::Undo.into()) };
            match outcome {
                Ok(_) | Err(LinkError::AlreadyEnrolled(_)) => {
                    self.click(reasons::CLICK_APPROVE_SEEN);
                    self.show_progress();
                    return Ok(());
                }
                Err(LinkError::Denied) => {
                    self.fail(reasons::LINK_DENIED, "the owner said this isn't their laptop");
                    self.link_failed("This laptop wasn't approved. If that was a mistake, try again.").await?;
                }
                Err(LinkError::Expired) => {
                    self.fail(reasons::LINK_EXPIRED, "the link ran out after 10 minutes");
                    self.link_failed("The link ran out after 10 minutes. Try again to get a new one.").await?;
                }
                Err(LinkError::Network(e)) => {
                    self.fail(reasons::LINK_NETWORK, e);
                    self.network_down().await?;
                }
                Err(e) => {
                    self.fail(reasons::LINK, e);
                    return self.something_didnt_pass().await;
                }
            }
        }
    }

    async fn link_failed(&mut self, message: &str) -> Result<(), Stop> {
        let (reason, words) = (self.reason.clone(), self.failure.clone());
        self.measure_detail(Step::Link.name(), "failed", reason, words.as_deref(), None);
        self.show(ToPage::LinkFailed { message: message.to_owned() });
        self.flush().await;
        self.wait_for(&FromPage::TryAgain).await?;
        self.click(reasons::CLICK_TRY_AGAIN);
        self.show_progress();
        Ok(())
    }

    async fn start(&mut self) -> Result<(), Stop> {
        loop {
            // The entry that starts it at sign-in; a kept install has none until Repair gets here.
            if let Err(e) = install::enable_at_sign_in(self.system)
                .map_err(|e| e.to_string())
                .and_then(|()| self.system.start_launcher())
            {
                self.fail(reasons::START_LAUNCHER, e);
                return self.something_didnt_pass().await;
            }
            match self.system.wait_listed().await {
                Ok(state) => {
                    self.listed = Some(state);
                    self.measure("listed", "passed", Some(reasons::listed(&format!("{state:?}"))), None);
                    return Ok(());
                }
                Err(e) => {
                    self.fail(reasons::START_LISTED, e);
                    self.network_down().await?;
                }
            }
        }
    }
}

/// The step name facts are measured under: `install-report.sh` shows them under their own heading.
pub const FACTS_STEP: &str = "facts";

/// `host:port` of a link, with the scheme's usual port when it names none: `https://s.example/x` is `s.example:443`.
#[must_use]
pub fn host_and_port(url: &str) -> Option<String> {
    let (scheme, rest) = url.split_once("://")?;
    let authority = rest.split(['/', '?', '#']).next()?.rsplit('@').next()?;
    let has_port = authority
        .rsplit_once(':')
        .is_some_and(|(_, port)| port.chars().all(|c| c.is_ascii_digit()) && !port.is_empty());
    match (authority.is_empty(), has_port, scheme) {
        (true, _, _) => None,
        (false, true, _) => Some(authority.to_owned()),
        (false, false, "https") => Some(format!("{authority}:443")),
        (false, false, _) => Some(format!("{authority}:80")),
    }
}

/// What is too old about the Linux layer, if anything: WSL itself, or the kernel it brings (`agent/distro/wsl-kernel.json`).
fn old_linux<R: idleo_release::wsl::Runner>(wsl: &Wsl<R>) -> Option<String> {
    match wsl.state() {
        WslState::Ready(version) => {
            let kernel = wsl.kernel().unwrap_or_default();
            (kernel::installed(&kernel) != kernel::Standing::Current)
                .then(|| format!("WSL {version} with Linux {kernel}; this needs Linux {}", kernel::minimum()))
        }
        WslState::TooOld(version) => Some(format!("WSL {version}; this needs {MIN_WSL_VERSION}")),
        WslState::Missing | WslState::NeedsRestart => Some("WSL doesn't answer".to_owned()),
    }
}

/// The GPUs that may host, by the one rule ([`cards`]), the one with the most memory first: it's the one jobs run on.
fn counting(gpus: &[Gpu]) -> Vec<Gpu> {
    let mut counting: Vec<Gpu> = gpus.iter().filter(|gpu| standing(gpu) == Standing::Counts).cloned().collect();
    counting.sort_by_key(|gpu| std::cmp::Reverse(gpu.vram_mb));
    counting
}

/// Why none of `gpus` may host, and the card to say it about: one whose driver may yet say, before one that's only small,
/// before one too old. `None` if any may host.
fn refusal(gpus: &[Gpu]) -> Option<(Standing, Gpu)> {
    if gpus.iter().any(|gpu| standing(gpu) == Standing::Counts) {
        return None;
    }
    // The card was there a moment ago and its driver has stopped answering.
    if gpus.is_empty() {
        let unnamed = Gpu { name: String::new(), vram_mb: 0, driver: String::new(), compute_capability: String::new() };
        return Some((Standing::Unreadable, unnamed));
    }
    [Standing::Unreadable, Standing::TooSmall, Standing::TooOld]
        .into_iter()
        .find_map(|refused| gpus.iter().find(|gpu| standing(gpu) == refused).map(|gpu| (refused, gpu.clone())))
}

fn standing(gpu: &Gpu) -> Standing {
    cards::standing(gpu.vram_mb, &gpu.compute_capability)
}

fn file_name(key: &str) -> String {
    std::path::Path::new(key)
        .file_name()
        .map_or_else(|| key.replace('/', "_"), |name| name.to_string_lossy().into_owned())
}

fn folder_size(dir: &std::path::Path) -> u64 {
    std::fs::read_dir(dir).map_or(0, |entries| {
        entries.filter_map(Result::ok).filter_map(|entry| entry.metadata().ok()).map(|meta| meta.len()).sum()
    })
}

/// How far setup has got in all, 0 to 100: the steps done, and `fraction` percent of the one under way.
#[must_use]
pub fn overall_percent(completed: &[Step], fraction: u32) -> u32 {
    let steps = u32::try_from(Step::ALL.len()).unwrap_or(8);
    let done = u32::try_from(completed.len()).unwrap_or(steps).min(steps);
    ((done * 100 + fraction.min(100)) / steps).min(100)
}

/// The progress screen for the download: its running count and how far it is, in the step and overall.
fn download_screen(completed: &[Step], detail: &str, done: u64, total: u64) -> ToPage {
    let percent = (done * 100).checked_div(total).map_or(0, |percent| u32::try_from(percent.min(100)).unwrap_or(100));
    ToPage::Progress {
        steps: Step::ALL
            .iter()
            .map(|step| StepView {
                label: step.label().to_owned(),
                state: if completed.contains(step) {
                    "done"
                } else if *step == Step::Download {
                    "current"
                } else {
                    "waiting"
                }
                .to_owned(),
                detail: (*step == Step::Download).then(|| detail.to_owned()),
                percent: (*step == Step::Download).then_some(percent),
            })
            .collect(),
        note: None,
        overall: overall_percent(completed, percent),
    }
}

/// How long is left of a download, in words, from the bytes `done` of `total` in `elapsed`: none until there is enough to go by
/// (3 seconds and a megabyte).
#[must_use]
pub fn time_left(done: u64, total: u64, elapsed: Duration) -> Option<String> {
    if done < 1_000_000 || elapsed < Duration::from_secs(3) || done >= total {
        return None;
    }
    let seconds = u128::from(total - done) * elapsed.as_millis() / (u128::from(done) * 1000);
    let seconds = u64::try_from(seconds).unwrap_or(u64::MAX);
    Some(match seconds {
        0..=59 => "less than a minute left".to_owned(),
        60..=3599 => format!("about {} min left", seconds.div_ceil(60)),
        _ => format!("about {} h {} min left", seconds / 3600, seconds % 3600 / 60),
    })
}

/// The drive a path is on, for "free up space on C:": `C:` from `C:\Users\…`. None for a path with no drive.
#[must_use]
pub fn drive_of(path: &str) -> Option<String> {
    let mut chars = path.chars();
    let (letter, colon) = (chars.next()?, chars.next()?);
    (letter.is_ascii_alphabetic() && colon == ':').then(|| format!("{}:", letter.to_ascii_uppercase()))
}

/// Whether an error says an antivirus took a file: Windows' "operation did not complete successfully because the file
/// contains a virus" (os error 225) or "…was deleted" (226), or the words themselves.
#[must_use]
pub fn looks_like_antivirus(error: &str) -> bool {
    let lower = error.to_lowercase();
    lower.contains("os error 225")
        || lower.contains("os error 226")
        || lower.contains("potentially unwanted software")
        || lower.contains("contains a virus")
}

/// Undoes setup: our distribution, the registry entries, the shortcut and both folders. `running` is the setup program
/// itself when it runs from inside them (after the restart).
#[must_use]
pub fn undo<S: System>(system: &S, running: Option<&std::path::Path>) -> install::Removal {
    install::remove_all(system, running)
}

/// [`undo`], leaving the `logs` folder: a development build's failed setup, whose log is how it gets looked at.
#[must_use]
pub fn undo_keeping_logs<S: System>(system: &S, running: Option<&std::path::Path>) -> install::Removal {
    install::remove_all_keeping(system, running, install::Keep::Logs)
}

/// Where setup keeps itself across the restart.
#[must_use]
pub fn resume_copy(layout: &paths::Layout) -> PathBuf {
    layout.setup_dir().join(paths::exe(paths::SETUP_EXE))
}
