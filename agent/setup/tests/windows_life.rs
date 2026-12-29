//! The whole life of the Windows app on a real Windows (ADR 0061): setup's own steps, the real launcher, tray, registry, Start
//! menu and disk; an update, its trial, a rollback; the uninstall; and a look for anything left. The Windows CI job runs it on
//! every push that touches the agent:
//!
//! ```text
//! IDLEO_LIFE_PROGRAMS=<target/release> cargo test -p setup --test windows_life -- --ignored --nocapture
//! ```
//!
//! What stands in, because GitHub's Windows machines have no WSL 2 and no NVIDIA card: `wsl.exe` (the same [`FakeWsl`] the logic
//! tests use, behind the same seam), the GPU (the agent runs with its own `--fake-gpu`, `examples/agent_with_an_invented_gpu.rs`),
//! and IdleO itself (the laptop is given a certificate and finds nobody at its address, so the agent stays offline). What only a
//! real laptop shows is in docs/windows-laptop-test.md.
//!
//! `%LOCALAPPDATA%` must be a new folder whose path has a space and letters that aren't English: that is a case of its own.
#![cfg(windows)]
#![allow(clippy::too_many_lines, reason = "one life, told in order")]
#![allow(clippy::unused_async_trait_impl, reason = "what stands in for IdleO answers at once")]

use std::collections::HashMap;
use std::io::{Read, Write};
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use ed25519_dalek::{Signer, SigningKey};
use idleo_agent::link::{LinkError, Linked, Progress};
use idleo_agent::owner::{MachineInputs, Sample};
use idleo_agent::pki::IssuedIdentity;
use idleo_agent::self_test::Report;
use idleo_agent::updater::Updater;
use idleo_launcher::uninstall::{self, Programs, SystemPrograms};
use idleo_release::apps::Apps;
use idleo_release::channel::{self, LinkState, Message};
use idleo_release::diagnostics;
use idleo_release::download::{self, DownloadError};
use idleo_release::install::{self, Machine};
use idleo_release::manifest::{Artifact, Distro, Manifest};
use idleo_release::minimums::{Minimums, WindowsVersion};
use idleo_release::paths::{self, Layout};
use idleo_release::registry::Registry;
use idleo_release::signature::SignatureGate;
use idleo_release::update_state::{Outcome, UpdateState};
use idleo_release::wsl::fake::FakeWsl;
use idleo_release::wsl::{Output, Runner, SystemRunner, Wsl};
use idleo_setup::ipc::{FromPage, Problem, ToPage};
use idleo_setup::scrub::Identity;
use idleo_setup::steps::{Config, Ending, Engine};
use idleo_setup::system::{FactsRequest, Gpu, InstallEvent, Latest, Rejected, System};
use idleo_setup::windows_system::WindowsSystem;
use sha2::{Digest, Sha256};
use tokio::sync::{mpsc, watch};
use uuid::Uuid;

/// `wsl.exe` is the fake; every other program is run.
#[derive(Clone)]
struct Seam(FakeWsl);

impl Runner for Seam {
    fn run(&self, program: &str, args: &[&str]) -> std::io::Result<Output> {
        if program == "wsl.exe" { self.0.run(program, args) } else { SystemRunner.run(program, args) }
    }
}

/// This Windows, with what GitHub's machines don't have answered for.
struct Laptop {
    real: WindowsSystem,
    wsl: Seam,
    latest: Latest,
    identity_key: String,
    issued: IssuedIdentity,
    opened: Mutex<Vec<String>>,
}

impl Machine for Laptop {
    fn layout(&self) -> &Layout {
        self.real.layout()
    }

    fn registry(&self) -> &dyn Registry {
        self.real.registry()
    }

    fn wsl_runner(&self) -> &dyn Runner {
        &self.wsl
    }

    fn shortcut_path(&self) -> PathBuf {
        self.real.shortcut_path()
    }

    fn create_shortcut(&self, link: &Path, target: &Path, arguments: &str) -> std::io::Result<()> {
        self.real.create_shortcut(link, target, arguments)
    }
}

impl System for Laptop {
    fn windows_version(&self) -> Result<WindowsVersion, String> {
        // GitHub's machine is a Windows Server, which can't host; what it really runs was printed.
        Ok(Minimums::built_in().a_current_windows())
    }

    fn gpus(&self) -> Result<Vec<Gpu>, String> {
        Ok(vec![Gpu {
            name: "NVIDIA GeForce RTX 4080 Laptop GPU".into(),
            vram_mb: 12_282,
            driver: Minimums::built_in().a_current_driver(),
            compute_capability: "8.9".into(),
        }])
    }

    fn nvidia_card(&self) -> bool {
        true
    }

    fn virtualization_enabled(&self) -> bool {
        true
    }

    fn synced_folders(&self) -> Vec<PathBuf> {
        self.real.synced_folders()
    }

    fn restart_pending(&self) -> bool {
        // GitHub's image may well be waiting for one; whether it is was printed.
        false
    }

    fn metered(&self) -> bool {
        self.real.metered()
    }

    fn wslconfig(&self) -> Option<String> {
        self.real.wslconfig()
    }

    fn free_disk_bytes(&self) -> Result<u64, String> {
        self.real.free_disk_bytes().map(|real| real.max(200_000_000_000))
    }

    fn total_memory_mb(&self) -> Option<u64> {
        Some(16_200)
    }

    fn on_battery(&self) -> bool {
        self.real.on_battery()
    }

    fn is_arm(&self) -> bool {
        self.real.is_arm()
    }

    fn is_s_mode(&self) -> bool {
        self.real.is_s_mode()
    }

    fn proxy_configured(&self) -> bool {
        self.real.proxy_configured()
    }

    fn open_idleo(&self) {
        self.real.open_idleo();
    }

    fn diagnostics_folder(&self) -> PathBuf {
        self.real.diagnostics_folder()
    }

    fn laptop_notes(&self) -> Vec<(String, String)> {
        self.real.laptop_notes()
    }

    fn reveal(&self, path: &Path) {
        self.real.reveal(path);
    }

    fn maker(&self) -> String {
        self.real.maker()
    }

    async fn latest(&self) -> Result<Latest, String> {
        Ok(Latest { server_time: Some(time::OffsetDateTime::now_utc()), ..self.latest.clone() })
    }

    async fn download(
        &self,
        url: &str,
        dest: &Path,
        artifact: &Artifact,
        progress: &mut (dyn FnMut(u64, u64) + Send),
    ) -> Result<(), DownloadError> {
        self.real.download(url, dest, artifact, progress).await
    }

    fn self_test(&self, agent: &Path, distro_version: &str, facts: Option<&FactsRequest>) -> Result<Report, String> {
        self.real.self_test(agent, distro_version, facts)
    }

    fn linked(&self) -> bool {
        self.real.linked()
    }

    async fn link(
        &self,
        _install: Uuid,
        _gpus: &[Gpu],
        progress: &mut dyn FnMut(Progress),
    ) -> Result<Linked, LinkError> {
        progress(Progress::Enrolling);
        idleo_agent::state::save(&self.layout().agent_dir(), &self.identity_key, &self.issued, false)
            .map_err(|e| LinkError::Refused(e.to_string()))?;
        Ok(Linked {
            host_id: self.issued.host_id,
            host_name: "The life test".into(),
            owner_hint: None,
            not_after: self.issued.not_after,
        })
    }

    fn start_launcher(&self) -> Result<(), String> {
        self.real.start_launcher()
    }

    async fn wait_listed(&self) -> Result<LinkState, String> {
        // The agent answers on its own pipe; IdleO, which would say where the host stands, isn't there.
        tokio::time::timeout(Duration::from_secs(60), async {
            loop {
                if let Ok(mut agent) = channel::connect()
                    && let Ok(Message::Status(_)) = agent.next().await
                {
                    return;
                }
                tokio::time::sleep(Duration::from_millis(500)).await;
            }
        })
        .await
        .map_err(|_| "the agent never answered on its pipe".to_owned())?;
        Ok(LinkState::PendingApproval)
    }

    fn open_url(&self, url: &str) {
        self.opened.lock().unwrap().push(url.to_owned());
    }

    fn restart_windows(&self) -> Result<(), String> {
        panic!("nothing here needs Windows to restart")
    }

    fn copy_self(&self, to: &Path) -> Result<(), String> {
        self.real.copy_self(to)
    }

    fn identity(&self) -> Identity {
        self.real.identity()
    }

    async fn send_events(&self, _install: Uuid, _events: Vec<InstallEvent>) -> Result<(), Rejected> {
        Ok(())
    }
}

/// Nobody at the machine.
struct Quiet;

impl MachineInputs for Quiet {
    fn sample(&self) -> Sample {
        Sample::QUIET
    }
}

type Files = Arc<Mutex<HashMap<String, Arc<Vec<u8>>>>>;

/// Serves what's in `files` by path, whole, as the release bucket's links would.
fn serve(files: Files) -> String {
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let address = listener.local_addr().unwrap();
    std::thread::spawn(move || {
        for socket in listener.incoming() {
            let Ok(mut socket) = socket else { return };
            let files = Arc::clone(&files);
            std::thread::spawn(move || {
                let mut request = [0u8; 4096];
                let read = socket.read(&mut request).unwrap_or(0);
                let line = String::from_utf8_lossy(&request[..read]).lines().next().unwrap_or("").to_owned();
                let body = files.lock().unwrap().get(line.split(' ').nth(1).unwrap_or("/")).cloned();
                let status = if body.is_some() { "200 OK" } else { "404 Not Found" };
                let body = body.unwrap_or_default();
                let head = format!("HTTP/1.1 {status}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len());
                let _ = socket.write_all(head.as_bytes()).and_then(|()| socket.write_all(&body));
            });
        }
    });
    format!("http://{address}")
}

fn artifact(file: String, bytes: &[u8]) -> Artifact {
    Artifact { file, sha256: download::hex(&Sha256::digest(bytes)), size: bytes.len() as u64 }
}

/// A signed release: this commit's programs as `version`, each version's launcher a different file (bytes after a program's end
/// change nothing it does), so an update has a new launcher to put in place.
fn release(files: &Files, base: &str, key: &SigningKey, version: &str, distro: &str) -> Latest {
    let built =
        PathBuf::from(std::env::var_os("IDLEO_LIFE_PROGRAMS").expect("IDLEO_LIFE_PROGRAMS: the built programs"));
    let agent = built.join("examples").join("agent_with_an_invented_gpu.exe");
    let mut zip = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
    let stored = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
    for program in paths::PROGRAMS {
        let from = match program {
            paths::AGENT_EXE | paths::HOSTD_EXE => agent.clone(),
            other => built.join(paths::exe(other)),
        };
        let mut bytes = std::fs::read(&from).unwrap_or_else(|e| panic!("{}: {e}", from.display()));
        if program == paths::LAUNCHER_EXE {
            bytes.extend_from_slice(version.as_bytes());
        }
        zip.start_file(paths::exe(program), stored).unwrap();
        zip.write_all(&bytes).unwrap();
    }
    let zip = zip.finish().unwrap().into_inner();
    let tarball = format!("the sealed linux image {distro}").into_bytes();
    let packed = artifact(format!("distro/idleo-distro-{distro}.tar.gz"), &tarball);
    let manifest = Manifest {
        version: version.into(),
        channel: "stable".into(),
        released_at: time::OffsetDateTime::now_utc(),
        rollout_percent: 100,
        min_windows_build: 19_045,
        app: artifact(format!("{version}/idleo-app-{version}.zip"), &zip),
        distro: Distro { version: distro.into(), file: packed.file, sha256: packed.sha256, size: packed.size },
        setup: artifact(format!("{version}/IdleO-Setup.exe"), b"setup"),
    };
    let manifest = serde_json::to_vec(&manifest).unwrap();
    let mut files = files.lock().unwrap();
    files.insert(format!("/app-{version}"), Arc::new(zip));
    files.insert(format!("/distro-{distro}"), Arc::new(tarball));
    Latest {
        signature: key.sign(&manifest).to_bytes().to_vec(),
        manifest,
        app_url: format!("{base}/app-{version}"),
        distro_url: format!("{base}/distro-{distro}"),
        minimums: None,
        server_time: None,
    }
}

/// A root, and a certificate for a new host as our CA writes them, for a laptop that never reaches IdleO.
fn identity() -> (String, String, IssuedIdentity) {
    let root_key = rcgen::KeyPair::generate().unwrap();
    let mut root = rcgen::CertificateParams::default();
    root.is_ca = rcgen::IsCa::Ca(rcgen::BasicConstraints::Unconstrained);
    let root_pem = root.self_signed(&root_key).unwrap().pem();

    let host_id = Uuid::new_v4();
    let not_after = time::OffsetDateTime::now_utc().replace_nanosecond(0).unwrap() + Duration::from_hours(24);
    let key = rcgen::KeyPair::generate().unwrap();
    let mut host = rcgen::CertificateParams::default();
    host.subject_alt_names = vec![rcgen::SanType::URI(format!("urn:idleo:host:{host_id}").try_into().unwrap())];
    host.not_before = not_after - Duration::from_hours(48);
    host.not_after = not_after;
    let certificate = host.signed_by(&key, &rcgen::Issuer::from_params(&root, &root_key)).unwrap();
    (root_pem, key.serialize_pem(), IssuedIdentity { chain: vec![certificate.der().clone()], host_id, not_after })
}

fn powershell(script: &str) -> String {
    let output = Command::new("powershell")
        .args(["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script])
        .output()
        .unwrap();
    let errors = String::from_utf8_lossy(&output.stderr);
    assert!(output.status.success(), "powershell failed: {errors}\n{script}");
    String::from_utf8_lossy(&output.stdout).trim().to_owned()
}

/// IdleO's running programs, as (process id, lower-case path).
fn running() -> Vec<(u32, String)> {
    powershell(
        "Get-CimInstance Win32_Process -Filter \"Name LIKE 'idleo-%'\" | ForEach-Object { \"$($_.ProcessId)|$($_.ExecutablePath)\" }",
    )
    .lines()
    .filter_map(|line| line.split_once('|'))
    .filter_map(|(id, path)| Some((id.trim().parse().ok()?, path.trim().to_lowercase())))
    .collect()
}

async fn until(what: &str, limit: Duration, mut done: impl FnMut() -> bool) {
    let started = Instant::now();
    while !done() {
        assert!(started.elapsed() < limit, "{what}: not within {limit:?}; running: {:?}\n{}", running(), logs());
        tokio::time::sleep(Duration::from_millis(500)).await;
    }
    println!("LIFE {what}: after {:.1} s", started.elapsed().as_secs_f32());
}

/// The programs' own logs, for a failure.
fn logs() -> String {
    let mut text = String::new();
    for entry in std::fs::read_dir(Layout::for_user().logs()).into_iter().flatten().filter_map(Result::ok) {
        let log = std::fs::read(entry.path()).unwrap_or_default();
        let log = String::from_utf8_lossy(&log);
        let last: Vec<&str> = log.lines().rev().take(40).collect();
        for part in ["--- ", &entry.path().display().to_string(), "\n"] {
            text.push_str(part);
        }
        text.push_str(&last.into_iter().rev().collect::<Vec<_>>().join("\n"));
        text.push('\n');
    }
    text
}

/// Waits for the agent and the tray of `version` to run, one each and nothing older, and to still be the same two processes ten
/// seconds later: neither is crashing.
async fn runs(version: &str) {
    let programs = || {
        let mut found: Vec<_> = running().into_iter().filter(|(_, path)| !path.contains(paths::LAUNCHER_EXE)).collect();
        found.sort_by(|a, b| a.1.cmp(&b.1));
        found
    };
    let expected = [paths::HOSTD_EXE, paths::TRAY_EXE].map(|name| format!("app-{version}\\{}", paths::exe(name)));
    let right = |found: &[(u32, String)]| {
        found.len() == 2 && found.iter().zip(&expected).all(|((_, path), end)| path.ends_with(end.as_str()))
    };
    until(&format!("the agent and the tray run from {version}"), Duration::from_secs(60), || right(&programs())).await;
    let first = programs();
    tokio::time::sleep(Duration::from_secs(10)).await;
    assert_eq!(first, programs(), "a program of {version} stopped and started again\n{}", logs());
    assert!(!Layout::for_user().crash_report().exists(), "a crash loop was reported\n{}", logs());
}

/// The agent as it ends once it has installed an update: with the exit code that asks the launcher for the new version. The agent
/// of this test can't be offered one itself, having no IdleO to hear it from.
fn agent_ends_for_its_update() {
    let ended = powershell(&format!(
        "$k = Add-Type -Name K -Namespace IdleOLife -PassThru -MemberDefinition \
         '[DllImport(\"kernel32.dll\")] public static extern bool TerminateProcess(IntPtr process, uint code);'; \
         $k::TerminateProcess((Get-Process {}).Handle, {})",
        paths::HOSTD_EXE,
        idleo_agent::updater::RESTART_FOR_UPDATE
    ));
    assert_eq!(ended, "True");
}

/// The updater of the running agent, version `version`, with the release key of this test.
fn updater(laptop: &Laptop, key: &SigningKey, version: &str) -> Arc<Updater> {
    let layout = laptop.layout().clone();
    let host = idleo_agent::host::Host::new(Arc::new(Quiet), layout.agent_dir(), false);
    Updater::new(
        layout,
        host,
        download::http_client().unwrap(),
        Arc::new(laptop.wsl.clone()),
        Some(key.verifying_key().to_bytes()),
        SignatureGate::of_this_program(),
        version,
        watch::channel(false).0,
        false,
    )
}

/// Offers `release` to the agent of version `from`, waits for its files, and installs it: the new version runs, on trial.
async fn update(laptop: &Laptop, key: &SigningKey, from: &str, release: Latest, to: &str) {
    let updater = updater(laptop, key, from);
    updater.offer(agent_proto::v1::UpdateAgent {
        version: to.into(),
        manifest: release.manifest,
        manifest_signature: release.signature,
        app_url: release.app_url,
        distro_url: release.distro_url,
        ..Default::default()
    });
    until(&format!("{to} is downloaded and checked"), Duration::from_secs(120), || updater.is_ready()).await;
    assert_eq!(updater.install_if_idle(true), Ok(true));
    let state = UpdateState::load(&laptop.layout().update_state()).unwrap();
    assert_eq!((state.trial.as_str(), state.previous.as_str(), &state.outcome), (to, from, &Outcome::Trial));
    agent_ends_for_its_update();
    runs(to).await;
}

fn ours(laptop: &Laptop) -> Vec<String> {
    Wsl::new(laptop.wsl_runner()).ours().unwrap()
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "changes this Windows account: only the Windows CI job runs it, on a machine thrown away after"]
async fn installed_updated_rolled_back_and_gone() {
    let local = std::env::var("LOCALAPPDATA").unwrap();
    assert!(local.contains(' ') && !local.is_ascii(), "LOCALAPPDATA must have a space and other letters: {local}");
    std::fs::create_dir_all(&local).unwrap();

    let key = SigningKey::from_bytes(&[7; 32]);
    let files = Files::default();
    let base = serve(Arc::clone(&files));
    let (ca_root_pem, identity_key, issued) = identity();
    let config = Config {
        api_url: "http://127.0.0.1:9".into(),
        host_url: "http://127.0.0.1:9".into(),
        site_url: "http://127.0.0.1:9".into(),
        control_plane_host: "127.0.0.1".into(),
        control_plane_port: 9,
        registry: None,
        code_signed: false,
        ca_root_pem,
    };
    let laptop = Laptop {
        real: WindowsSystem::new(config.clone()).unwrap(),
        wsl: Seam(FakeWsl::ready()),
        latest: release(&files, &base, &key, "0.2.0", "0.1.0"),
        identity_key,
        issued,
        opened: Mutex::default(),
    };
    laptop.wsl.0.add_foreign("Ubuntu");
    println!(
        "LIFE this machine: Windows build {:?}, NVIDIA card {}, virtualization {}, free disk {:?}, restart pending {}, metered {}, proxy {}, OneDrive {:?}, maker {}",
        laptop.real.windows_version(),
        laptop.real.nvidia_card(),
        laptop.real.virtualization_enabled(),
        laptop.real.free_disk_bytes(),
        laptop.real.restart_pending(),
        laptop.real.metered(),
        laptop.real.proxy_configured(),
        laptop.real.synced_folders(),
        laptop.real.maker(),
    );
    assert_eq!(install::leftovers(&laptop), Vec::<String>::new(), "this machine isn't new");
    let layout = laptop.layout().clone();
    let apps = Apps::new(layout.clone());
    // What the job's earlier steps left in the temporary folder (the unit tests' own folders) isn't the app's.
    let before = left_behind();
    // Setup's window isn't opened here, so this stands for its browser's folder. The programs delete what they still have open
    // (that folder, the uninstaller's own copy) once they've exited, whatever the path's letters.
    std::fs::create_dir_all(layout.setup_window().join("EBWebView")).unwrap();
    for (name, folder) in [("a folder", true), ("a file.exe", false)] {
        let path = PathBuf::from(&local).join(name);
        if folder {
            std::fs::create_dir_all(path.join("in it")).unwrap();
        } else {
            std::fs::write(&path, "x").unwrap();
        }
        install::remove_after_exit(&path);
        until(&format!("{name} left open goes"), Duration::from_secs(30), || !path.exists()).await;
    }

    // Setup, from its first screen to its last.
    let (send, mut events) = mpsc::unbounded_channel();
    send.send(FromPage::SetUp).unwrap();
    let mut last = None;
    let mut page = |screen: ToPage| {
        match &screen {
            // The person's own Ubuntu is named once, and they say "Got it".
            ToPage::Fix { problem: Problem::OtherLinuxApps, .. } => send.send(FromPage::Fix).unwrap(),
            ToPage::Fix { problem, text, .. } => panic!("setup stopped at {problem:?}: {text}\n{}", logs()),
            _ => {}
        }
        last = Some(screen);
    };
    let ending =
        Engine::new(&laptop, config, Some(key.verifying_key().to_bytes()), &mut page, &mut events).run(false).await;
    assert_eq!(ending, Ending::Done { pending: true }, "{last:?}\n{}", logs());
    runs("0.2.0").await;

    // What it wrote, and where Windows looks for it.
    let registry = laptop.registry();
    let launcher = layout.launcher().display().to_string();
    assert_eq!(registry.get(install::RUN_KEY, install::RUN_VALUE), Some(format!("\"{launcher}\" start")));
    assert_eq!(registry.get(install::UNINSTALL_KEY, "UninstallString"), Some(format!("\"{launcher}\" uninstall")));
    assert_eq!(registry.get(install::UNINSTALL_KEY, "DisplayVersion").as_deref(), Some("0.2.0"));
    assert_eq!(
        registry.get(&format!(r"{}\shell\open\command", install::PROTOCOL_KEY), ""),
        Some(format!("\"{launcher}\" open \"%1\""))
    );
    // Read through Explorer's own object: `WScript.Shell` can't read a path with letters outside Windows' code page.
    let shortcut = laptop.shortcut_path();
    let link = powershell(&format!(
        "$l = (New-Object -ComObject Shell.Application).NameSpace('{}').ParseName('{}').GetLink; \
         \"$(Test-Path -LiteralPath $l.Path)|$(Split-Path -Leaf $l.Path)|$($l.Arguments)\"",
        shortcut.parent().unwrap().display(),
        shortcut.file_name().unwrap().display()
    ));
    assert_eq!(link, format!("True|{}|open", paths::exe(paths::LAUNCHER_EXE)), "the Start-menu item");
    assert_eq!(ours(&laptop), ["IdleO-0.1.0"]);
    // Nothing of ours is a scheduled task or a firewall rule, ever: the Run entry starts it, and it only dials out.
    assert_eq!(tasks_and_firewall_rules(), "");

    // The Start-menu item finds the running app and has it open its window.
    let opened = powershell(&format!(
        "(Start-Process -FilePath '{}' -PassThru -Wait).ExitCode",
        laptop.shortcut_path().display()
    ));
    assert_eq!(opened, "0", "the running app didn't answer the Start-menu item\n{}", logs());

    // An update to a newer build of this commit, with a new Linux space, which confirms itself.
    let newer = release(&files, &base, &key, "0.3.0", "0.2.0");
    update(&laptop, &key, "0.2.0", newer, "0.3.0").await;
    assert_eq!(ours(&laptop), ["IdleO-0.1.0", "IdleO-0.2.0"], "the old Linux space stays for the trial");
    updater(&laptop, &key, "0.3.0").welcomed(async { true }).await;
    assert_eq!(UpdateState::load(&layout.update_state()).unwrap().outcome, Outcome::Confirmed);
    assert_eq!(ours(&laptop), ["IdleO-0.2.0"], "and goes once it's confirmed");
    updater(&laptop, &key, "0.3.0").result_acked();

    // The next sign-in: what Windows runs is the Run entry. The update's launcher swaps itself in.
    SystemPrograms.stop_all();
    until("everything stops", Duration::from_secs(30), || running().is_empty()).await;
    assert!(layout.launcher_staged().exists(), "the update brought a new launcher");
    let at_sign_in = registry.get(install::RUN_KEY, install::RUN_VALUE).unwrap();
    assert!(Command::new("cmd").raw_arg(format!("/c start \"\" {at_sign_in}")).status().unwrap().success());
    runs("0.3.0").await;
    assert!(!layout.launcher_staged().exists());
    assert_eq!(
        std::fs::read(layout.launcher()).unwrap(),
        std::fs::read(apps.program("0.3.0", paths::LAUNCHER_EXE)).unwrap()
    );

    // "Send diagnostics" holds every program's log and what WSL says, and neither the key nor who this is.
    let who = idleo_release::scrub::Identity::from_environment();
    let folder = std::env::temp_dir().join("windows-life-diagnostics");
    let now = time::OffsetDateTime::now_utc();
    let saved = diagnostics::write_zip(&layout, &who, "0.3.0", now, &laptop.laptop_notes(), &folder).unwrap();
    let mut saved = zip::ZipArchive::new(std::fs::File::open(saved).unwrap()).unwrap();
    let mut names = Vec::new();
    for at in 0..saved.len() {
        let mut file = saved.by_index(at).unwrap();
        let mut text = String::new();
        file.read_to_string(&mut text).unwrap();
        names.push(file.name().unwrap().into_owned());
        for private in ["PRIVATE KEY", "BEGIN CERTIFICATE", who.user.as_str(), who.machine.as_str()] {
            assert!(private.is_empty() || !text.contains(private), "{private:?} is in {}", names[at]);
        }
    }
    println!("LIFE diagnostics hold {names:?}");
    drop(saved);
    std::fs::remove_dir_all(&folder).unwrap();
    for name in ["logs/hostd.log", "logs/tray.log", "logs/launcher.log", "wsl-version.txt", "gpu.txt", "agent.toml"] {
        assert!(names.iter().any(|held| held == name), "{name} isn't in {names:?}");
    }

    // An update that never confirms itself is rolled back: its five minutes are over at once here.
    let failing = release(&files, &base, &key, "0.4.0", "0.2.0");
    update(&laptop, &key, "0.3.0", failing, "0.4.0").await;
    let mut trial = UpdateState::load(&layout.update_state()).unwrap();
    trial.started_at -= idleo_release::update_state::TRIAL_LIMIT;
    trial.save(&layout.update_state()).unwrap();
    runs("0.3.0").await;
    assert_eq!(apps.current().as_deref(), Some("0.3.0"));
    assert_eq!(
        UpdateState::load(&layout.update_state()).unwrap().outcome,
        Outcome::RolledBack { reason: "the new version wasn't confirmed within 5 minutes".into() }
    );

    // Uninstalling: the agent is asked to say goodbye (it can't reach IdleO, and says so), then everything goes.
    let mut agent = channel::connect().expect("the agent answers the uninstaller");
    let finished = uninstall::uninstall(&laptop, Some(&mut agent), &SystemPrograms, false, &mut |shown| {
        println!("LIFE {}", shown.text);
    })
    .await;
    assert_eq!(finished.problems, Vec::<String>::new());
    assert!(!finished.told, "there is no IdleO here to tell");
    assert!(finished.screen.text.starts_with(uninstall::NOTHING_LEFT), "{}", finished.screen.text);

    // And nothing is left: by our own list, and by looking.
    assert_eq!(install::leftovers(&laptop), Vec::<String>::new());
    assert_eq!(running(), []);
    assert_eq!(laptop.wsl.0.state().distros.keys().collect::<Vec<_>>(), ["Ubuntu"], "only ours went");
    assert!(!layout.shared().exists());
    assert_eq!(tasks_and_firewall_rules(), "");
    let left: Vec<String> = left_behind().into_iter().filter(|found| !before.contains(found)).collect();
    assert_eq!(left, Vec::<String>::new(), "left behind");
    println!("LIFE nothing is left");
}

/// Files, folders and registry entries of this account that name IdleO.
fn left_behind() -> Vec<String> {
    powershell(
        "$ours = '\\bidleo\\b'; \
         $folders = $env:LOCALAPPDATA, $env:APPDATA, $env:ProgramData, \"$env:USERPROFILE\\AppData\\Local\", \"$env:USERPROFILE\\Desktop\"; \
         Get-ChildItem -LiteralPath $folders -Recurse -Force -ErrorAction SilentlyContinue | \
           Where-Object { $_.Name -match $ours } | ForEach-Object { \"file $($_.FullName)\" }; \
         Get-ChildItem HKCU:\\Software -Recurse -ErrorAction SilentlyContinue | \
           Where-Object { $_.Name -match $ours } | ForEach-Object { \"key $($_.Name)\" }; \
         foreach ($run in 'Run', 'RunOnce') { \
           (Get-ItemProperty \"HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\$run\" -ErrorAction SilentlyContinue).PSObject.Properties | \
           Where-Object { \"$($_.Name) $($_.Value)\" -match $ours } | ForEach-Object { \"$run $($_.Name)\" } }; \
         exit 0",
    )
    .lines()
    // Windows' own record that an app once sent a notification or was opened isn't ours to delete, and does nothing.
    .filter(|line| !["Notifications\\", "\\Explorer\\", "\\Search\\"].iter().any(|own| line.contains(own)))
    .map(str::to_owned)
    .collect()
}

/// Scheduled tasks and firewall rules that name IdleO or run one of its programs.
fn tasks_and_firewall_rules() -> String {
    powershell(
        "$ours = '\\bidleo\\b'; \
         Get-ScheduledTask | Where-Object { \"$($_.TaskPath)$($_.TaskName) $($_.Actions.Execute)\" -match $ours } | \
           ForEach-Object { \"task $($_.TaskName)\" }; \
         Get-NetFirewallRule | Where-Object { \"$($_.DisplayName) $($_.Name)\" -match $ours } | \
           ForEach-Object { \"firewall rule $($_.DisplayName)\" }; \
         Get-NetFirewallApplicationFilter | Where-Object { $_.Program -match $ours } | \
           ForEach-Object { \"firewall rule for $($_.Program)\" }",
    )
}
