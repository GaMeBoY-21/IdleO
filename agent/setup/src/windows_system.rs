//! The real machine for setup: NVML, the registry, `wsl.exe`, the network and the processes it starts.

use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use base64::Engine as _;
use idleo_agent::link::{self, LinkError, LinkGpu, Linked, Progress};
use idleo_agent::self_test::Report;
use idleo_release::channel::{LinkState, Message};
use idleo_release::download::DownloadError;
use idleo_release::install::{Machine, SystemMachine};
use idleo_release::manifest::Artifact;
use idleo_release::minimums::WindowsVersion;
use idleo_release::paths::Layout;
use idleo_release::registry::Registry;
use idleo_release::wsl::{self, Runner, SystemRunner};
use uuid::Uuid;

use crate::scrub::Identity;
use crate::steps::Config;
use crate::system::{FactsRequest, Gpu, InstallEvent, Latest, Rejected, System};

/// `CREATE_NO_WINDOW`: no console flashes up.
const CREATE_NO_WINDOW: u32 = 0x0800_0000;
/// How long to wait for the agent's first word from IdleO after starting it.
const LISTED_WAITS: Duration = Duration::from_secs(180);

/// The laptop itself.
pub struct WindowsSystem {
    machine: SystemMachine,
    client: reqwest::Client,
    config: Config,
}

impl WindowsSystem {
    /// This laptop, with the addresses `config` names.
    ///
    /// # Errors
    /// If the HTTP client can't be made.
    pub fn new(config: Config) -> Result<Self, String> {
        Ok(Self { machine: SystemMachine::new(), client: idleo_release::download::http_client()?, config })
    }
}

impl Machine for WindowsSystem {
    fn layout(&self) -> &Layout {
        self.machine.layout()
    }

    fn registry(&self) -> &dyn Registry {
        self.machine.registry()
    }

    fn wsl_runner(&self) -> &dyn Runner {
        self.machine.wsl_runner()
    }

    fn shortcut_path(&self) -> std::path::PathBuf {
        self.machine.shortcut_path()
    }

    fn create_shortcut(&self, link: &Path, target: &Path, arguments: &str) -> std::io::Result<()> {
        self.machine.create_shortcut(link, target, arguments)
    }
}

#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct LatestResponse {
    manifest: String,
    signature: String,
    /// The minimums for Windows and the driver, from a control plane that has some (ADR 0092).
    minimums: Option<String>,
    minimums_signature: Option<String>,
    urls: Urls,
}

#[derive(serde::Deserialize)]
struct Urls {
    app: String,
    distro: String,
}

impl System for WindowsSystem {
    fn total_memory_mb(&self) -> Option<u64> {
        idleo_agent::system::total_memory_mb()
    }

    fn windows_version(&self) -> Result<WindowsVersion, String> {
        let (build, revision, edition, client) = agent_windows::windows_version().map_err(|e| e.to_string())?;
        Ok(WindowsVersion { build, revision, edition, client })
    }

    fn gpus(&self) -> Result<Vec<Gpu>, String> {
        let source = idleo_agent::telemetry::system().map_err(|e| e.to_string())?;
        Ok(source
            .gpus()
            .map_err(|e| e.to_string())?
            .into_iter()
            .map(|gpu| Gpu {
                name: gpu.name,
                vram_mb: gpu.vram_mb,
                driver: gpu.driver_version,
                compute_capability: gpu.compute_capability,
            })
            .collect())
    }

    fn nvidia_card(&self) -> bool {
        // Windows' own list of display adapters, with or without a driver: an NVIDIA one has PCI vendor 10DE in its
        // instance id. If the list can't be had, the card counts as there, and setup asks for the driver as before.
        use std::os::windows::process::CommandExt;
        match std::process::Command::new("pnputil")
            .args(["/enum-devices", "/class", "Display"])
            .creation_flags(CREATE_NO_WINDOW)
            .output()
        {
            Ok(output) if output.status.success() => {
                String::from_utf8_lossy(&output.stdout).to_ascii_uppercase().contains("VEN_10DE")
            }
            _ => true,
        }
    }

    fn virtualization_enabled(&self) -> bool {
        agent_windows::virtualization_enabled()
    }

    fn synced_folders(&self) -> Vec<std::path::PathBuf> {
        ["OneDrive", "OneDriveConsumer", "OneDriveCommercial"]
            .iter()
            .filter_map(std::env::var_os)
            .map(std::path::PathBuf::from)
            .collect()
    }

    fn restart_pending(&self) -> bool {
        // Windows Update's and the servicing stack's own marks, readable by any account.
        use std::os::windows::process::CommandExt;
        [
            r"HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\WindowsUpdate\Auto Update\RebootRequired",
            r"HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Component Based Servicing\RebootPending",
        ]
        .iter()
        .any(|key| {
            std::process::Command::new("reg")
                .args(["query", key])
                .creation_flags(CREATE_NO_WINDOW)
                .output()
                .is_ok_and(|output| output.status.success())
        })
    }

    fn metered(&self) -> bool {
        agent_windows::connection_is_metered().unwrap_or(false)
    }

    fn wslconfig(&self) -> Option<String> {
        let profile = std::env::var_os("USERPROFILE")?;
        wsl::read_wslconfig(Path::new(&profile)).ok().flatten()
    }

    fn free_disk_bytes(&self) -> Result<u64, String> {
        let mut folder = self.layout().data().to_path_buf();
        while !folder.exists() {
            if !folder.pop() {
                break;
            }
        }
        agent_windows::free_disk_space(&folder).map_err(|e| e.to_string())
    }

    fn on_battery(&self) -> bool {
        agent_windows::ac_line_status().is_ok_and(|status| status == 0)
    }

    fn is_arm(&self) -> bool {
        agent_windows::is_arm()
    }

    fn is_s_mode(&self) -> bool {
        agent_windows::is_s_mode()
    }

    fn proxy_configured(&self) -> bool {
        const KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Internet Settings";
        let enabled =
            agent_windows::registry::get_dword(KEY, "ProxyEnable").ok().flatten().is_some_and(|value| value == 1);
        let server = agent_windows::registry::get_string(KEY, "ProxyServer")
            .ok()
            .flatten()
            .is_some_and(|text| !text.trim().is_empty());
        let script = agent_windows::registry::get_string(KEY, "AutoConfigURL")
            .ok()
            .flatten()
            .is_some_and(|text| !text.trim().is_empty());
        (enabled && server) || script
    }

    fn open_idleo(&self) {
        use std::os::windows::process::CommandExt;
        let _ =
            std::process::Command::new(self.layout().launcher()).arg("open").creation_flags(CREATE_NO_WINDOW).spawn();
    }

    fn diagnostics_folder(&self) -> std::path::PathBuf {
        idleo_release::diagnostics::default_folder()
    }

    fn laptop_notes(&self) -> Vec<(String, String)> {
        let runner: Arc<dyn Runner> = Arc::new(SystemRunner);
        idleo_release::diagnostics::laptop(&runner, self.layout())
    }

    fn reveal(&self, path: &Path) {
        let _ = std::process::Command::new("explorer").arg(format!("/select,{}", path.display())).spawn();
    }

    fn maker(&self) -> String {
        let maker = agent_windows::system_manufacturer().unwrap_or_default().to_lowercase();
        [
            ("asus", "asus"),
            ("micro-star", "msi"),
            ("msi", "msi"),
            ("lenovo", "lenovo"),
            ("hewlett", "hp"),
            ("hp", "hp"),
            ("acer", "acer"),
            ("dell", "dell"),
        ]
        .iter()
        .find(|(found, _)| maker.contains(found))
        .map_or("other", |(_, page)| page)
        .to_owned()
    }

    async fn latest(&self) -> Result<Latest, String> {
        let url = format!("{}/v1/agent-releases/latest", self.config.api_url.trim_end_matches('/'));
        let response = self.client.get(url).send().await.map_err(|e| e.to_string())?;
        if !response.status().is_success() {
            return Err(format!("IdleO answered {}", response.status()));
        }
        let server_time = response
            .headers()
            .get(reqwest::header::DATE)
            .and_then(|value| value.to_str().ok())
            .and_then(idleo_release::clock::parse_http_date);
        let body: LatestResponse = response.json().await.map_err(|e| e.to_string())?;
        let decode = |text: String| base64::engine::general_purpose::STANDARD.decode(text).map_err(|e| e.to_string());
        let signature = decode(body.signature)?;
        let minimums = match body.minimums.zip(body.minimums_signature) {
            Some((list, signature)) => Some((list.into_bytes(), decode(signature)?)),
            None => None,
        };
        Ok(Latest {
            minimums,
            manifest: body.manifest.into_bytes(),
            signature,
            app_url: body.urls.app,
            distro_url: body.urls.distro,
            server_time,
        })
    }

    async fn download(
        &self,
        url: &str,
        dest: &Path,
        artifact: &Artifact,
        progress: &mut (dyn FnMut(u64, u64) + Send),
    ) -> Result<(), DownloadError> {
        idleo_release::download::download(&self.client, url, dest, artifact, progress).await.map(|_| ())
    }

    fn self_test(&self, agent: &Path, distro_version: &str, facts: Option<&FactsRequest>) -> Result<Report, String> {
        use std::os::windows::process::CommandExt;
        let mut command = std::process::Command::new(agent);
        command.args(["self-test", "--json", "--distro", distro_version]);
        if let Some(request) = facts {
            command.arg("--facts");
            if let Some(storage) = &request.storage {
                command.args(["--storage", storage]);
            }
        }
        let output = command.creation_flags(CREATE_NO_WINDOW).output().map_err(|e| e.to_string())?;
        let text = String::from_utf8_lossy(&output.stdout);
        serde_json::from_str(text.lines().last().unwrap_or("")).map_err(|e| format!("the self-test's answer: {e}"))
    }

    fn linked(&self) -> bool {
        idleo_agent::state::is_enrolled(&self.layout().agent_dir()).unwrap_or(false)
    }

    async fn link(
        &self,
        install_id: Uuid,
        gpus: &[Gpu],
        progress: &mut dyn FnMut(Progress),
    ) -> Result<Linked, LinkError> {
        let roots =
            idleo_agent::pki::load_roots(&self.layout().agent_dir().join("ca-root.pem")).map_err(LinkError::Refused)?;
        let target = idleo_agent::tls::Target::tcp(&self.config.control_plane_host, self.config.control_plane_port)
            .map_err(LinkError::Refused)?;
        let settings = link::Settings {
            api_url: self.config.api_url.clone(),
            machine: link::Machine {
                name: link::local_machine_name(),
                os: link::os_name().to_owned(),
                agent_version: idleo_agent::AGENT_VERSION.to_owned(),
                gpus: gpus
                    .iter()
                    .take(8)
                    .map(|gpu| LinkGpu { model: gpu.name.clone(), vram_mb: gpu.vram_mb })
                    .collect(),
                install_id: Some(install_id),
            },
            target,
            roots,
            data_dir: self.layout().agent_dir(),
            force: false,
            poll_interval: None,
        };
        let client = idleo_agent::storage::http_client().map_err(LinkError::Refused)?;
        link::link(&settings, &client, progress).await
    }

    fn start_launcher(&self) -> Result<(), String> {
        use std::os::windows::process::CommandExt;
        std::process::Command::new(self.layout().launcher())
            .arg("start")
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map(|_| ())
            .map_err(|e| e.to_string())
    }

    async fn wait_listed(&self) -> Result<LinkState, String> {
        tokio::time::timeout(LISTED_WAITS, async {
            loop {
                if let Ok(mut client) = idleo_release::channel::connect() {
                    while let Ok(message) = client.next().await {
                        if let Message::Status(status) = message
                            && matches!(status.link_state, LinkState::PendingApproval | LinkState::Active)
                        {
                            return status.link_state;
                        }
                    }
                }
                tokio::time::sleep(Duration::from_secs(1)).await;
            }
        })
        .await
        .map_err(|_| "the app didn't hear from IdleO in time".to_owned())
    }

    fn open_url(&self, url: &str) {
        let _ = idleo_release::browser::open(url);
    }

    fn restart_windows(&self) -> Result<(), String> {
        use std::os::windows::process::CommandExt;
        std::process::Command::new("shutdown")
            .args(["/r", "/t", "0"])
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map(|_| ())
            .map_err(|e| e.to_string())
    }

    fn copy_self(&self, to: &Path) -> Result<(), String> {
        let me = std::env::current_exe().map_err(|e| e.to_string())?;
        if me == to {
            return Ok(());
        }
        if let Some(parent) = to.parent() {
            std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        std::fs::copy(me, to).map(|_| ()).map_err(|e| e.to_string())
    }

    fn identity(&self) -> Identity {
        let var = |name: &str| std::env::var(name).unwrap_or_default();
        Identity { profile: var("USERPROFILE"), user: var("USERNAME"), machine: var("COMPUTERNAME") }
    }

    async fn send_events(&self, install_id: Uuid, events: Vec<InstallEvent>) -> Result<(), Rejected> {
        let url = format!("{}/v1/host-installs/{install_id}/events", self.config.api_url.trim_end_matches('/'));
        let sent = self
            .client
            .post(url)
            .json(&serde_json::json!({ "events": events }))
            .timeout(Duration::from_secs(5))
            .send()
            .await;
        match sent {
            Ok(answer) if answer.status().is_success() => Ok(()),
            Ok(answer) => {
                let status = answer.status().as_u16().to_string();
                let answer = answer.text().await.unwrap_or_default();
                Err(Rejected { status, answer })
            }
            Err(e) => Err(Rejected { status: "no answer".to_owned(), answer: e.to_string() }),
        }
    }
}
