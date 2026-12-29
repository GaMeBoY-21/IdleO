//! The setup window's messages (ADR 0033, ADR 0061): one typed module for what Rust tells the page and what the page tells Rust,
//! as JSON. Rust sends with `evaluate_script("window.idleo.receive(…)")`; the page sends with `window.ipc.postMessage`.
//!
//! Every way setup can go wrong, and the one thing it only says (their other Linux apps), is a [`Problem`]: it has plain words ([`Problem::words`]), one button ([`Problem::button`]) and,
//! where there is somewhere to go to fix it, one address ([`Problem::address`]). `reasons.rs` is the other half: the short
//! codes the same problems are measured under.

use serde::{Deserialize, Serialize};

/// A way setup can go wrong, with its one screen and one button.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Problem {
    /// Windows is older than 10 22H2.
    WindowsTooOld,
    /// Windows runs in S mode, which only runs apps from the Microsoft Store.
    WindowsSMode,
    /// The processor is ARM, which IdleO doesn't support yet.
    ArmLaptop,
    /// An NVIDIA graphics card is in the laptop, but Windows can't use it: it's switched off, or has no driver.
    NoNvidiaGpu,
    /// No NVIDIA graphics card at all: only Intel or AMD graphics.
    NoNvidiaCard,
    /// An NVIDIA graphics card from before the GTX 16 series: the software jobs use no longer supports it.
    CardTooOld,
    /// An NVIDIA graphics card new enough, with too little memory.
    CardTooSmall,
    /// An NVIDIA graphics card whose driver doesn't say what it can run.
    CardUnreadable,
    /// The NVIDIA driver is older than we support.
    DriverTooOld,
    /// Virtualization is off in the firmware.
    VirtualizationOff,
    /// WSL, or the Linux kernel it brings, is older than we host on, and updating it didn't change that.
    LinuxTooOld,
    /// Nothing wrong: the owner has other Linux apps, which share Windows' Linux layer with ours (ADR 0081). Said once.
    OtherLinuxApps,
    /// Nothing wrong: turning WSL on asks for an administrator, so the prompt is explained first. Said once, and again if it
    /// was declined.
    AdminPermission,
    /// WSL is set to mirrored networking (`.wslconfig`), which the sandbox wasn't built for.
    MirroredNetwork,
    /// Another Windows account of this laptop hosts already: one laptop hosts from one account.
    AnotherAccount,
    /// This account's app folder is on a network share or inside `OneDrive`, where a WSL disk can't live.
    AppFolderElsewhere,
    /// The clock is too wrong for a secure connection.
    ClockWrong,
    /// Nothing wrong: the connection is metered, and setup says how much it downloads before it does. Said once.
    Metered,
    /// Windows sees the NVIDIA card, but its Linux layer doesn't.
    GpuNotInLinux,
    /// Windows is online, but its Linux layer can't reach the internet (a VPN or a company network, most often).
    LinuxOffline,
    /// Not enough free disk.
    NotEnoughDisk,
    /// Running on battery.
    OnBattery,
    /// An antivirus took a file setup downloaded or wrote.
    AntivirusBlocked,
    /// The self-test didn't pass, or the download didn't match the release.
    SomethingDidntPass,
    /// IdleO can't be reached: no internet, or a proxy in the way.
    CantReachIdleo,
}

/// What the words on a problem's screen may mention.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Facts {
    /// How many GB to free up.
    pub free_up_gb: u64,
    /// The drive setup installs to, for example `C:`.
    pub drive: String,
    /// How many GB are free there now.
    pub free_gb: u64,
    /// How many GB IdleO needs.
    pub needed_gb: u64,
    /// The file an antivirus blocked.
    pub file: String,
    /// The PC is set to go through a proxy.
    pub proxy: bool,
    /// The graphics card found, as its driver names it.
    pub card: String,
    /// Its memory, in MB.
    pub card_mb: i32,
    /// The graphics driver found.
    pub driver: String,
    /// The owner's other Linux apps, by name.
    pub other_linux: Vec<String>,
    /// The Windows user another account hosts as.
    pub other_account: String,
    /// How many GB setup still downloads.
    pub download_gb: u64,
}

impl Facts {
    /// The card in a sentence: `an NVIDIA GeForce GTX 1060 6GB`.
    fn card(&self) -> String {
        if self.card.is_empty() { "an NVIDIA card".to_owned() } else { format!("an {}", self.card) }
    }

    /// Its memory in GB as it's sold: "2", or "3.9" where the whole number would round up to one that's enough.
    fn card_gb(&self) -> String {
        let whole = (self.card_mb + 512) / 1024;
        if whole < idleo_release::cards::least_memory_gb() {
            whole.to_string()
        } else {
            format!("{}.{}", self.card_mb / 1000, self.card_mb % 1000 / 100)
        }
    }
}

impl Problem {
    /// Every problem, for the preview and the tests.
    pub const ALL: [Self; 25] = [
        Self::WindowsTooOld,
        Self::WindowsSMode,
        Self::ArmLaptop,
        Self::NoNvidiaGpu,
        Self::NoNvidiaCard,
        Self::CardTooOld,
        Self::CardTooSmall,
        Self::CardUnreadable,
        Self::DriverTooOld,
        Self::VirtualizationOff,
        Self::LinuxTooOld,
        Self::OtherLinuxApps,
        Self::AdminPermission,
        Self::MirroredNetwork,
        Self::AnotherAccount,
        Self::AppFolderElsewhere,
        Self::ClockWrong,
        Self::Metered,
        Self::GpuNotInLinux,
        Self::LinuxOffline,
        Self::NotEnoughDisk,
        Self::OnBattery,
        Self::AntivirusBlocked,
        Self::SomethingDidntPass,
        Self::CantReachIdleo,
    ];

    /// Its name, as the page and the measurements know it.
    #[must_use]
    pub fn name(self) -> &'static str {
        match self {
            Self::WindowsTooOld => "windows_too_old",
            Self::WindowsSMode => "windows_s_mode",
            Self::ArmLaptop => "arm_laptop",
            Self::NoNvidiaGpu => "no_nvidia_gpu",
            Self::NoNvidiaCard => "no_nvidia_card",
            Self::CardTooOld => "card_too_old",
            Self::CardTooSmall => "card_too_small",
            Self::CardUnreadable => "card_unreadable",
            Self::DriverTooOld => "driver_too_old",
            Self::VirtualizationOff => "virtualization_off",
            Self::LinuxTooOld => "linux_too_old",
            Self::OtherLinuxApps => "other_linux_apps",
            Self::AdminPermission => "admin_permission",
            Self::MirroredNetwork => "mirrored_network",
            Self::AnotherAccount => "another_account",
            Self::AppFolderElsewhere => "app_folder_elsewhere",
            Self::ClockWrong => "clock_wrong",
            Self::Metered => "metered",
            Self::GpuNotInLinux => "gpu_not_in_linux",
            Self::LinuxOffline => "linux_offline",
            Self::NotEnoughDisk => "not_enough_disk",
            Self::OnBattery => "on_battery",
            Self::AntivirusBlocked => "antivirus_blocked",
            Self::SomethingDidntPass => "something_didnt_pass",
            Self::CantReachIdleo => "cant_reach_idleo",
        }
    }

    /// The big words and the plain ones under them.
    #[must_use]
    #[allow(clippy::too_many_lines)] // One arm a problem, each with its words: the whole table reads best in one place.
    pub fn words(self, facts: &Facts) -> (String, String) {
        let (title, text) = match self {
            Self::WindowsTooOld => (
                "Windows needs an update".to_owned(),
                "It's missing security fixes that keep renters' jobs apart from your laptop: update to a supported Windows 11, or Windows 10 22H2 with extended security updates, and we'll carry on by ourselves.".to_owned(),
            ),
            Self::WindowsSMode => (
                "Windows is in S mode".to_owned(),
                "S mode only runs apps from the Microsoft Store, so IdleO can't run on this laptop. It isn't supported.".to_owned(),
            ),
            Self::ArmLaptop => (
                "This laptop isn't supported yet".to_owned(),
                "It has an ARM processor. IdleO works on laptops with an Intel or AMD processor for now.".to_owned(),
            ),
            Self::NoNvidiaGpu => (
                "We can't see your NVIDIA graphics card".to_owned(),
                "It's switched off or has no driver. If your laptop's own app has a graphics mode such as Eco or Integrated, choose Standard; otherwise install NVIDIA's driver. We'll carry on by ourselves.".to_owned(),
            ),
            Self::NoNvidiaCard => (
                "This laptop has no NVIDIA graphics card".to_owned(),
                "IdleO rents out NVIDIA graphics cards. Intel and AMD graphics can't run the jobs renters bring, so this laptop can't host.".to_owned(),
            ),
            Self::CardTooOld => (
                "This graphics card is too old".to_owned(),
                format!(
                    "Yours is {}. The software renters' jobs use no longer supports cards this old. IdleO needs a GTX 16, an RTX 20 or anything newer.",
                    facts.card()
                ),
            ),
            Self::CardTooSmall => (
                "This graphics card has too little memory".to_owned(),
                format!(
                    "Yours is {} with {} GB. {} GB is the least renters' jobs can use, so this laptop can't host.",
                    facts.card(),
                    facts.card_gb(),
                    idleo_release::cards::least_memory_gb()
                ),
            ),
            Self::CardUnreadable => (
                "We can't check your graphics card".to_owned(),
                format!(
                    "The driver didn't say what {} can run, so we can't tell if it can host. Install NVIDIA's latest driver and we'll carry on by ourselves.",
                    facts.card()
                ),
            ),
            Self::DriverTooOld => (
                "Your graphics driver is too old".to_owned(),
                "It's missing security fixes that keep renters' jobs apart from your laptop: install NVIDIA's latest (about 2 minutes) and we'll carry on by ourselves.".to_owned(),
            ),
            Self::VirtualizationOff => (
                "Virtualization is off".to_owned(),
                "It's one setting in your laptop's startup menu (the BIOS). Turn on Virtualization (it may be called Intel VT-x, AMD-V or SVM), restart, then open IdleO setup again. If you've done it already, check again.".to_owned(),
            ),
            Self::LinuxTooOld => (
                "Windows' Linux layer needs an update".to_owned(),
                "It's missing security fixes that keep renters' jobs apart from your laptop: run Windows Update, restart, and we'll carry on by ourselves.".to_owned(),
            ),
            Self::OtherLinuxApps => (
                "You have other Linux apps".to_owned(),
                idleo_brand::shared_layer::words(&facts.other_linux).unwrap_or_default(),
            ),
            Self::AdminPermission => (
                "Windows will ask for permission".to_owned(),
                "Turning on Windows' Linux layer needs an administrator's yes, once. If this account isn't an administrator, someone who is types their password in the box Windows shows.".to_owned(),
            ),
            Self::MirroredNetwork => (
                idleo_brand::mirrored_network::TITLE.to_owned(),
                idleo_brand::mirrored_network::FIX.to_owned(),
            ),
            Self::AnotherAccount => {
                let who = if facts.other_account.is_empty() { "another account" } else { facts.other_account.as_str() };
                (
                    "IdleO is set up for another Windows account".to_owned(),
                    format!("One laptop hosts from one Windows account, and here that's {who}. Sign in as {who} to host, or remove IdleO there first."),
                )
            }
            Self::AppFolderElsewhere => (
                "Your app folder isn't on this laptop".to_owned(),
                "This Windows account keeps its app folder on a network drive or in OneDrive, and IdleO's Linux space must be on the laptop's own disk. Use an account whose folders are on this laptop.".to_owned(),
            ),
            Self::ClockWrong => (
                "Your laptop's clock is wrong".to_owned(),
                "Secure connections need the right time. Turn on Set time automatically in Windows' date and time settings, and we'll carry on by ourselves.".to_owned(),
            ),
            Self::Metered => (
                "You're on a metered connection".to_owned(),
                format!("Setup downloads about {} GB. If your data is limited, connect to Wi-Fi without a limit first; otherwise, carry on.", facts.download_gb.max(1)),
            ),
            Self::GpuNotInLinux => (
                "Linux can't see your graphics card".to_owned(),
                "Windows sees your NVIDIA card, but its Linux layer doesn't. Restart the laptop, choose Standard if its own app has a graphics mode, update NVIDIA's driver, then check again.".to_owned(),
            ),
            Self::LinuxOffline => (
                "Linux apps can't reach the internet".to_owned(),
                "Windows is online, but its Linux layer isn't. A VPN or a company network often does this: turn the VPN off or try another network, then check again.".to_owned(),
            ),
            Self::NotEnoughDisk => {
                let drive = if facts.drive.is_empty() { "your drive" } else { facts.drive.as_str() };
                (
                    "Not enough free space".to_owned(),
                    format!(
                        "IdleO needs {} GB free on {drive}, and there are {}. Free up {} GB and we'll carry on by ourselves.",
                        facts.needed_gb, facts.free_gb, facts.free_up_gb
                    ),
                )
            }
            Self::OnBattery => (
                "Plug in your laptop".to_owned(),
                "Setup is quicker and safer plugged in, and IdleO only works on mains power. We'll carry on the moment it is.".to_owned(),
            ),
            Self::AntivirusBlocked => {
                let file = if facts.file.is_empty() { "a file" } else { facts.file.as_str() };
                (
                    "Your antivirus blocked a file".to_owned(),
                    format!("It blocked {file}. Allow it in your antivirus, or add IdleO's folder to what it leaves alone, then try again."),
                )
            }
            Self::SomethingDidntPass => (
                "Something didn't pass".to_owned(),
                "We've been told; you don't need to do anything.".to_owned(),
            ),
            Self::CantReachIdleo => (
                "Check your connection".to_owned(),
                if facts.proxy {
                    "We can't reach IdleO. This PC is set to use a proxy, which IdleO can't go through yet: turn it off, or use another network, then try again.".to_owned()
                } else {
                    "We can't reach IdleO. Check this laptop is online, then try again.".to_owned()
                },
            ),
        };
        (title, text)
    }

    /// The one button.
    #[must_use]
    pub fn button(self) -> &'static str {
        match self {
            Self::WindowsTooOld | Self::LinuxTooOld => "Open Windows Update",
            Self::OtherLinuxApps => "Got it",
            Self::AdminPermission => "Continue",
            Self::Metered => "Download anyway",
            Self::ClockWrong => "Open time settings",
            Self::NoNvidiaGpu | Self::CardUnreadable | Self::DriverTooOld => "Get NVIDIA's driver",
            Self::VirtualizationOff
            | Self::OnBattery
            | Self::MirroredNetwork
            | Self::GpuNotInLinux
            | Self::LinuxOffline => "Check again",
            Self::NotEnoughDisk => "Open Storage settings",
            Self::AntivirusBlocked | Self::CantReachIdleo => "Try again",
            Self::WindowsSMode
            | Self::ArmLaptop
            | Self::NoNvidiaCard
            | Self::CardTooOld
            | Self::CardTooSmall
            | Self::AnotherAccount
            | Self::AppFolderElsewhere
            | Self::SomethingDidntPass => "Close",
        }
    }

    /// Where the button goes, if it opens something: the page that fixes it.
    #[must_use]
    pub fn address(self) -> Option<&'static str> {
        match self {
            Self::WindowsTooOld | Self::LinuxTooOld => Some("ms-settings:windowsupdate"),
            Self::NoNvidiaGpu | Self::CardUnreadable | Self::DriverTooOld => Some(NVIDIA_DRIVERS),
            Self::NotEnoughDisk => Some("ms-settings:storagesense"),
            Self::ClockWrong => Some("ms-settings:dateandtime"),
            _ => None,
        }
    }

    /// Whether setup checks again by itself every few seconds and carries on the moment it's fixed.
    #[must_use]
    pub fn rechecks(self) -> bool {
        matches!(
            self,
            Self::WindowsTooOld
                | Self::NoNvidiaGpu
                | Self::CardUnreadable
                | Self::DriverTooOld
                | Self::VirtualizationOff
                | Self::LinuxTooOld
                | Self::NotEnoughDisk
                | Self::OnBattery
                | Self::MirroredNetwork
                | Self::ClockWrong
        )
    }

    /// Whether the person has nothing to fix: the laptop can't host, and the button closes setup.
    #[must_use]
    pub fn is_final(self) -> bool {
        matches!(
            self,
            Self::WindowsSMode
                | Self::ArmLaptop
                | Self::NoNvidiaCard
                | Self::CardTooOld
                | Self::CardTooSmall
                | Self::AnotherAccount
                | Self::AppFolderElsewhere
        )
    }

    /// A second, quiet link under the button, if there is one: "Show me how for my laptop".
    #[must_use]
    pub fn help(self) -> Option<&'static str> {
        (self == Self::VirtualizationOff).then_some("Show me how for my laptop")
    }
}

/// Where NVIDIA's driver is had.
pub const NVIDIA_DRIVERS: &str = "https://www.nvidia.com/en-us/software/nvidia-app/";

/// One step on the progress screen.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StepView {
    /// Its plain words, for example "Checking your laptop".
    pub label: String,
    /// `done`, `current`, `waiting` or `failed`.
    pub state: String,
    /// A detail under it, for example "Downloading · 120 of 310 MB".
    pub detail: Option<String>,
    /// How far this step is, 0 to 100, when it can say (the download).
    #[serde(default)]
    pub percent: Option<u32>,
}

/// The disk limit setup would set, in GB, and the others to choose from.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiskOffer {
    /// The one picked.
    pub gb: u32,
    /// Every choice, smallest first.
    pub choices: Vec<u32>,
}

/// What Rust tells the page.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "screen", rename_all = "snake_case")]
pub enum ToPage {
    /// The first screen, or "already set up" with Open IdleO and Repair.
    Welcome {
        /// IdleO is already installed and linked here.
        already_set_up: bool,
        /// A development build says so in its title.
        dev_build: bool,
        /// An earlier setup stopped part-way and was kept: Repair carries on from the step that didn't pass.
        unfinished: bool,
        /// The demo: nothing is installed, and the page says so.
        #[serde(default)]
        demo: bool,
        /// This build isn't signed with a code-signing certificate yet, so the page says what Windows' `SmartScreen` showed.
        #[serde(default)]
        unsigned: bool,
        /// The disk renters' jobs may use, to change before anything is installed; none once the owner has a setting.
        #[serde(default)]
        disk: Option<DiskOffer>,
        /// What this laptop's memory keeps from it, said before anything is installed.
        #[serde(default)]
        memory_note: Option<String>,
    },
    /// The steps, ticked as they go.
    Progress {
        /// Every step, in order.
        steps: Vec<StepView>,
        /// A message shown under the list, if any.
        note: Option<String>,
        /// How far setup has got in all, 0 to 100.
        #[serde(default)]
        overall: u32,
    },
    /// A problem with one button.
    Fix {
        /// Which.
        problem: Problem,
        /// The big words.
        title: String,
        /// What it says.
        text: String,
        /// The button.
        button: String,
        /// Checking again by itself.
        rechecking: bool,
        /// A development build offers "Keep it for troubleshooting" beside the button.
        keep: bool,
        /// A quiet link under the button, for the way to fix it.
        #[serde(default)]
        help: Option<String>,
    },
    /// Approve in the browser.
    Approve {
        /// The machine's name, shown big.
        machine_name: String,
        /// The approval page.
        url: String,
        /// The same, without `https://`, to type on a phone.
        short_url: String,
    },
    /// The link was denied or ran out.
    LinkFailed {
        /// What happened, in plain words.
        message: String,
    },
    /// Windows needs one restart.
    Restart {
        /// A Windows update is waiting for a restart, so it comes before WSL is turned on.
        #[serde(default)]
        update_waiting: bool,
    },
    /// Set up.
    Done {
        /// The host waits for IdleO's check (the pilot); false when it's live.
        pending: bool,
        /// A development build says when IdleO didn't take setup's measurements: `422`, `no answer`.
        report_problem: Option<String>,
    },
    /// A development build's last screen after a setup that didn't finish: where the log is.
    Stopped {
        /// Kept for troubleshooting, not undone.
        kept: bool,
        /// The setup log's file.
        log: String,
        /// When IdleO didn't take setup's measurements: `422`, `no answer`.
        report_problem: Option<String>,
    },
    /// Diagnostics were saved, and where: shown on whatever screen asked.
    DiagnosticsSaved {
        /// The zip's file.
        path: String,
    },
    /// Diagnostics couldn't be saved.
    DiagnosticsFailed {
        /// Why, in plain words.
        message: String,
    },
}

/// What the page tells Rust.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum FromPage {
    /// The page has loaded.
    Ready,
    /// Set up (click 2), or Repair.
    SetUp,
    /// Another disk limit than the one setup picked, on the first screen.
    DiskLimit {
        /// In GB.
        gb: u32,
    },
    /// A fix screen's button.
    Fix,
    /// A fix screen's quiet link: show me how.
    Help,
    /// Try again (a link denied or expired, or IdleO unreachable).
    TryAgain,
    /// Open the approval page again.
    OpenAgain,
    /// Restart now.
    RestartNow,
    /// Restart later.
    Later,
    /// Close: the window asks "Stop setting up?" itself.
    Close,
    /// Keep it for troubleshooting (development builds): leave what's installed and close.
    Keep,
    /// Yes, stop setting up: undo everything and close.
    ConfirmClose,
    /// "Open IdleO" on the already-installed screen.
    OpenIdleo,
    /// "Send diagnostics" on any failure.
    Diagnostics,
    /// Show the saved diagnostics in Explorer.
    ShowDiagnostics,
}

impl FromPage {
    /// Reads a message from the page; `None` for anything else.
    #[must_use]
    pub fn parse(text: &str) -> Option<Self> {
        serde_json::from_str(text).ok()
    }
}

/// The script that hands a message to the page.
///
/// # Panics
/// Never: the types always serialise.
#[must_use]
pub fn script(message: &ToPage) -> String {
    format!("window.idleo.receive({});", serde_json::to_string(message).expect("the page's messages serialise"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn messages_round_trip_as_json() {
        let messages = [
            ToPage::Welcome {
                already_set_up: false,
                dev_build: true,
                unfinished: false,
                demo: false,
                unsigned: true,
                disk: None,
                memory_note: None,
            },
            ToPage::Fix {
                problem: Problem::DriverTooOld,
                title: "Your graphics driver is too old".into(),
                text: "Update it".into(),
                button: "Get NVIDIA's driver".into(),
                rechecking: true,
                keep: false,
                help: None,
            },
            ToPage::Approve {
                machine_name: "ASUS ROG Strix".into(),
                url: "https://app.idleo.in/link/1/".into(),
                short_url: "app.idleo.in/link/1/".into(),
            },
            ToPage::Done { pending: true, report_problem: Some("422".into()) },
            ToPage::Stopped { kept: true, log: r"C:\x\setup.log".into(), report_problem: None },
            ToPage::DiagnosticsSaved { path: r"C:\Users\x\Downloads\IdleO-diagnostics.zip".into() },
        ];
        for message in messages {
            let text = serde_json::to_string(&message).unwrap();
            assert_eq!(serde_json::from_str::<ToPage>(&text).unwrap(), message);
        }
        assert!(
            script(&ToPage::Restart { update_waiting: false })
                .starts_with("window.idleo.receive({\"screen\":\"restart\",\"update_waiting\":false}")
        );
    }

    #[test]
    fn the_page_messages_parse_and_anything_else_is_ignored() {
        assert_eq!(FromPage::parse(r#"{"type":"set_up"}"#), Some(FromPage::SetUp));
        assert_eq!(FromPage::parse(r#"{"type":"confirm_close"}"#), Some(FromPage::ConfirmClose));
        assert_eq!(FromPage::parse(r#"{"type":"keep"}"#), Some(FromPage::Keep));
        assert_eq!(FromPage::parse(r#"{"type":"open_idleo"}"#), Some(FromPage::OpenIdleo));
        assert_eq!(FromPage::parse(r#"{"type":"diagnostics"}"#), Some(FromPage::Diagnostics));
        assert_eq!(FromPage::parse(r#"{"type":"format_disk"}"#), None);
        assert_eq!(FromPage::parse("nonsense"), None);
    }

    fn facts() -> Facts {
        Facts {
            free_up_gb: 29,
            drive: "C:".into(),
            free_gb: 31,
            needed_gb: 60,
            file: "idleo-distro.tar.gz".into(),
            proxy: false,
            card: "NVIDIA GeForce MX450".into(),
            card_mb: 2_048,
            driver: "511.00".into(),
            other_linux: vec!["Ubuntu".into(), "docker-desktop".into()],
            other_account: "Asha".into(),
            download_gb: 3,
        }
    }

    #[test]
    fn every_problem_has_a_title_plain_words_and_exactly_one_button() {
        for problem in Problem::ALL {
            let (title, text) = problem.words(&facts());
            assert!(!title.is_empty() && !title.ends_with('.'), "{problem:?}");
            assert!(text.ends_with('.') && text.chars().count() < 260, "{problem:?}: {text}");
            assert!(!problem.button().is_empty() && problem.button().chars().count() <= 24, "{problem:?}");
            assert!(
                !text.contains("BIOS") || problem == Problem::VirtualizationOff,
                "jargon only where it can't be helped"
            );
        }
    }

    #[test]
    fn each_problem_says_what_the_table_in_the_brief_says() {
        let words = |problem: Problem| problem.words(&facts()).1;
        assert!(words(Problem::WindowsTooOld).contains("22H2") && words(Problem::WindowsTooOld).contains("Windows 11"));
        assert!(
            words(Problem::WindowsSMode).contains("S mode") && words(Problem::WindowsSMode).contains("isn't supported")
        );
        assert!(
            words(Problem::ArmLaptop).contains("ARM") && words(Problem::ArmLaptop).contains("yet")
                || Problem::ArmLaptop.words(&facts()).0.contains("yet")
        );
        assert_eq!(Problem::NoNvidiaGpu.address(), Some(NVIDIA_DRIVERS));
        assert_eq!(Problem::DriverTooOld.address(), Some(NVIDIA_DRIVERS));
        assert_eq!(
            Problem::NotEnoughDisk.words(&facts()).1,
            "IdleO needs 60 GB free on C:, and there are 31. Free up 29 GB and we'll carry on by ourselves."
        );
        assert!(
            words(Problem::OnBattery).contains("Plug in") || Problem::OnBattery.words(&facts()).0.contains("Plug in")
        );
        assert_eq!(Problem::OnBattery.button(), "Check again");
        assert_eq!(Problem::VirtualizationOff.button(), "Check again");
        assert_eq!(Problem::VirtualizationOff.help(), Some("Show me how for my laptop"));
        assert!(words(Problem::AntivirusBlocked).contains("idleo-distro.tar.gz"));
        assert!(words(Problem::CantReachIdleo).contains("online"));
        assert!(
            words(Problem::AnotherAccount).contains("that's Asha")
                && words(Problem::AnotherAccount).contains("Sign in as Asha")
        );
        assert!(words(Problem::Metered).contains("about 3 GB"));
        assert!(words(Problem::MirroredNetwork).contains("networkingMode=mirrored"));
        assert!(words(Problem::NoNvidiaCard).contains("Intel and AMD"));
        assert!(words(Problem::AdminPermission).contains("administrator"));
        assert_eq!(Problem::ClockWrong.address(), Some("ms-settings:dateandtime"));
        for told in [Problem::AdminPermission, Problem::Metered, Problem::OtherLinuxApps] {
            assert!(!told.is_final() && !told.rechecks() && told.address().is_none(), "{told:?} only says something");
        }
    }

    #[test]
    fn a_proxy_is_named_when_one_is_set() {
        let behind = Facts { proxy: true, ..facts() };
        assert!(Problem::CantReachIdleo.words(&behind).1.contains("proxy"));
        assert!(!Problem::CantReachIdleo.words(&facts()).1.contains("proxy"));
    }

    #[test]
    fn a_laptop_that_cant_host_has_a_final_screen_and_a_fixable_one_carries_on_by_itself() {
        for problem in Problem::ALL {
            assert!(!(problem.is_final() && problem.rechecks()), "{problem:?} can't be both");
        }
        assert!(Problem::ArmLaptop.is_final() && Problem::WindowsSMode.is_final() && Problem::CardTooOld.is_final());
        assert!(
            Problem::VirtualizationOff.rechecks() && Problem::OnBattery.rechecks() && Problem::NotEnoughDisk.rechecks()
        );
        assert!(!Problem::CantReachIdleo.rechecks(), "a connection is retried by the button");
    }

    #[test]
    fn the_names_are_unique_and_the_page_can_use_them() {
        let names: std::collections::HashSet<_> = Problem::ALL.iter().map(|problem| problem.name()).collect();
        assert_eq!(names.len(), Problem::ALL.len());
        for problem in Problem::ALL {
            assert_eq!(serde_json::to_string(&problem).unwrap(), format!("\"{}\"", problem.name()));
        }
    }
}
