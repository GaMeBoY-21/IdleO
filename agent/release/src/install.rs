//! What an installed IdleO is, written in one place and removed in one place (ADR 0033): the setup app writes it,
//! and both the setup app's "Stop setting up?" and the launcher's uninstall remove it.
//!
//! - `HKCU\…\Run\IdleO`: `"…\idleo-launcher.exe" start`, so it starts at sign-in.
//! - `HKCU\…\RunOnce\IdleO Setup`: `"…\IdleO-Setup.exe" --resume`, only across the one restart WSL may need.
//! - `HKCU\…\Uninstall\IdleO`: what Settings → Apps shows, and its `UninstallString`.
//! - The Start-menu shortcut "IdleO", with our AppUserModelID (which is also what groups our toasts).
//! - `HKCU\Software\Classes\idleo`: the `idleo:` address a toast opens, which the launcher turns into the right tab of
//!   the IdleO window.
//! - Our WSL distributions (`IdleO-…`), the data folder and the programs folder.
//! - `%ProgramData%\IdleO\host-account.json`: which Windows account hosts on this laptop. One laptop hosts from one
//!   account, or two accounts' agents would rent out one GPU twice; setup in another account is refused while it's there.
//!
//! The owner's own distributions, `.wslconfig` and anything else of theirs are never touched.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use crate::paths::{self, Layout};
use crate::registry::{Registry, Value};
use crate::wsl::{Runner, Wsl};

/// Starts the launcher at sign-in.
pub const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
/// The Run entry's name.
pub const RUN_VALUE: &str = crate::PRODUCT;
/// Carries setup on after the restart WSL may need.
pub const RUNONCE_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\RunOnce";
/// The RunOnce entry's name.
pub const RUNONCE_VALUE: &str = "IdleO Setup";
/// The Uninstall entry, per user.
pub const UNINSTALL_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Uninstall\IdleO";
/// The `idleo:` address's registration, per user: a toast's click opens `idleo:open/earnings` and the launcher answers.
pub const PROTOCOL_KEY: &str = r"Software\Classes\idleo";
/// Groups the shortcut, the tray and notifications under one app in Windows.
pub const APP_USER_MODEL_ID: &str = "IdleO.Host";
/// The Uninstall entry's publisher.
pub const PUBLISHER: &str = "IdleO";

/// What installing and removing touch on a machine: the folders, the registry, WSL and the Start menu.
pub trait Machine: Send + Sync {
    /// The app's folders.
    fn layout(&self) -> &Layout;
    /// `HKEY_CURRENT_USER`.
    fn registry(&self) -> &dyn Registry;
    /// What runs `wsl.exe`.
    fn wsl_runner(&self) -> &dyn Runner;
    /// Where the Start-menu shortcut goes.
    fn shortcut_path(&self) -> PathBuf;
    /// Makes the Start-menu shortcut.
    ///
    /// # Errors
    /// If it can't be made.
    fn create_shortcut(&self, link: &Path, target: &Path, arguments: &str) -> io::Result<()>;
}

/// The Run entry's command: the launcher, started at sign-in.
#[must_use]
pub fn run_command(layout: &Layout) -> String {
    format!("\"{}\" start", layout.launcher().display())
}

/// The RunOnce entry's command: setup, carrying on after the restart.
#[must_use]
pub fn resume_command(setup_copy: &Path) -> String {
    format!("\"{}\" --resume", setup_copy.display())
}

/// Which account hosts on this laptop, as `host-account.json` holds it.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct HostAccount {
    /// The Windows user name, for the words another account's setup shows.
    pub user: String,
    /// That account's data folder (`%LOCALAPPDATA%\IdleO`), which tells one account's install from another's.
    pub data: PathBuf,
}

/// Notes that this account hosts on this laptop.
///
/// # Errors
/// If the file can't be written.
pub fn claim(machine: &dyn Machine, user: &str) -> io::Result<()> {
    let layout = machine.layout();
    fs::create_dir_all(layout.shared())?;
    let account = HostAccount { user: user.to_owned(), data: layout.data().to_owned() };
    let temporary = layout.shared().join("host-account.json.tmp");
    fs::write(&temporary, serde_json::to_vec_pretty(&account).map_err(io::Error::other)?)?;
    fs::rename(temporary, layout.host_account())
}

/// The account `host-account.json` names, if it is one of ours.
fn our_claim(layout: &Layout) -> Option<HostAccount> {
    let account: HostAccount = serde_json::from_slice(&fs::read(layout.host_account()).ok()?).ok()?;
    same_folder(&account.data, layout.data()).then_some(account)
}

/// The Windows user another account of this laptop hosts as, if one does. The file outlives an account deleted without
/// uninstalling, so it counts only while that account's data folder may still be there: gone (not found) frees the
/// laptop; there, or unreadable because it is another person's, still holds it.
#[must_use]
pub fn another_account(machine: &dyn Machine) -> Option<String> {
    let layout = machine.layout();
    let account: HostAccount = serde_json::from_slice(&fs::read(layout.host_account()).ok()?).ok()?;
    if same_folder(&account.data, layout.data()) {
        return None;
    }
    match fs::metadata(&account.data) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => None,
        _ => Some(account.user),
    }
}

/// Whether two folders are the same as Windows compares them: ignoring case.
fn same_folder(a: &Path, b: &Path) -> bool {
    a.to_string_lossy().to_lowercase() == b.to_string_lossy().to_lowercase()
}

/// Writes the Run entry, so the launcher starts at sign-in.
///
/// # Errors
/// If it can't be written.
pub fn enable_at_sign_in(machine: &dyn Machine) -> io::Result<()> {
    machine.registry().set(RUN_KEY, RUN_VALUE, &Value::Text(run_command(machine.layout())))
}

/// Writes the Run entry, the Start-menu shortcut and the Uninstall entry for `version`, whose files take `size_kb`.
///
/// # Errors
/// If one can't be written.
pub fn register(machine: &dyn Machine, version: &str, size_kb: u32) -> io::Result<()> {
    let layout = machine.layout();
    let registry = machine.registry();
    let launcher = layout.launcher();
    enable_at_sign_in(machine)?;
    machine.create_shortcut(&machine.shortcut_path(), &launcher, "open")?;
    let text = |value: String| Value::Text(value);
    for (name, value) in [
        ("DisplayName", text(crate::PRODUCT.to_owned())),
        ("Publisher", text(PUBLISHER.to_owned())),
        ("DisplayVersion", text(version.to_owned())),
        ("DisplayIcon", text(format!("{},0", launcher.display()))),
        ("InstallLocation", text(layout.programs().display().to_string())),
        ("UninstallString", text(format!("\"{}\" uninstall", launcher.display()))),
        ("EstimatedSize", Value::Number(size_kb)),
        ("NoModify", Value::Number(1)),
        ("NoRepair", Value::Number(1)),
    ] {
        registry.set(UNINSTALL_KEY, name, &value)?;
    }
    for (key, name, value) in [
        (PROTOCOL_KEY, "", "URL:IdleO".to_owned()),
        (PROTOCOL_KEY, "URL Protocol", String::new()),
        (&format!(r"{PROTOCOL_KEY}\shell\open\command"), "", format!("\"{}\" open \"%1\"", launcher.display())),
    ] {
        registry.set(key, name, &Value::Text(value))?;
    }
    Ok(())
}

/// Turns "Start with Windows" on or off: the Run entry that starts the launcher at sign-in.
///
/// # Errors
/// If the entry can't be written or deleted.
pub fn set_start_with_windows(machine: &dyn Machine, on: bool) -> io::Result<()> {
    if on { enable_at_sign_in(machine) } else { machine.registry().delete_value(RUN_KEY, RUN_VALUE) }
}

/// Whether the Run entry that starts IdleO at sign-in is there.
#[must_use]
pub fn starts_with_windows(machine: &dyn Machine) -> bool {
    machine.registry().get(RUN_KEY, RUN_VALUE).is_some()
}

/// Everything an uninstall removes, in plain words, for the person to read before it happens. `keep_earnings` leaves the
/// earnings history kept on this laptop (the uninstaller asks first).
#[must_use]
pub fn inventory(machine: &dyn Machine, keep_earnings: bool) -> Vec<String> {
    let mut list = vec![
        "IdleO's programs".to_owned(),
        "The tray icon, the IdleO window and the Start-menu item".to_owned(),
        "What starts IdleO when Windows starts".to_owned(),
        "The idleo: address Windows opens from a notification".to_owned(),
        "Your IdleO settings and this laptop's link to your account".to_owned(),
        "The log files".to_owned(),
        "Downloads and setup's own files".to_owned(),
    ];
    if let Ok(ours) = Wsl::new(machine.wsl_runner()).ours() {
        for name in ours {
            list.push(format!("The Linux space {name}, with its disk"));
        }
    }
    if our_claim(machine.layout()).is_some() {
        list.push("The note that this Windows account hosts on this laptop".to_owned());
    }
    if !keep_earnings {
        list.push("The earnings history kept on this laptop".to_owned());
    }
    list
}

/// Updates the Uninstall entry's version after an update.
///
/// # Errors
/// If it can't be written.
pub fn set_version(machine: &dyn Machine, version: &str) -> io::Result<()> {
    machine.registry().set(UNINSTALL_KEY, "DisplayVersion", &Value::Text(version.to_owned()))
}

/// Whether IdleO is installed on this machine: the Uninstall entry and a current version.
#[must_use]
pub fn is_installed(machine: &dyn Machine) -> bool {
    machine.registry().get(UNINSTALL_KEY, "UninstallString").is_some()
        && crate::apps::Apps::new(machine.layout().clone()).current().is_some()
}

/// What a removal did.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct Removal {
    /// Our distributions unregistered (their disks with them).
    pub distros: Vec<String>,
    /// A file that couldn't be deleted because it's running (the launcher itself): delete it once it exits.
    pub leftover: Option<PathBuf>,
    /// What couldn't be removed, in plain words; empty when everything went.
    pub problems: Vec<String>,
}

/// What a removal leaves on purpose.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Keep {
    /// Nothing: the uninstall, and a release build's setup.
    Nothing,
    /// The data folder's `logs`, so a development build's failed setup can be read afterwards.
    Logs,
    /// The data folder's `earnings`, the history shown in the window: the uninstaller asks whether to keep it.
    Earnings,
}

/// Removes everything of ours: our distributions, the registry entries, the shortcut, the data folder and the
/// programs folder. `running` is a program that can't be deleted yet because it is the one running this; it's left,
/// with the folder holding it, and named in [`Removal::leftover`]. Keeps going past a failure, and says what failed.
#[must_use]
pub fn remove_all(machine: &dyn Machine, running: Option<&Path>) -> Removal {
    remove_all_keeping(machine, running, Keep::Nothing)
}

/// [`remove_all`], leaving what `keep` says.
#[must_use]
pub fn remove_all_keeping(machine: &dyn Machine, running: Option<&Path>, keep: Keep) -> Removal {
    let mut removal = Removal::default();
    let wsl = Wsl::new(machine.wsl_runner());
    match wsl.ours() {
        Ok(ours) => {
            for name in ours {
                match wsl.unregister(&name) {
                    Ok(()) => removal.distros.push(name),
                    Err(e) => removal.problems.push(e.to_string()),
                }
            }
        }
        // No WSL means nothing of ours registered in it.
        Err(crate::wsl::WslError::NotFound(_)) => {}
        Err(e) => removal.problems.push(e.to_string()),
    }
    let registry = machine.registry();
    for result in [
        registry.delete_value(RUN_KEY, RUN_VALUE),
        registry.delete_value(RUNONCE_KEY, RUNONCE_VALUE),
        registry.delete_key(UNINSTALL_KEY),
        registry.delete_key(PROTOCOL_KEY),
    ] {
        if let Err(e) = result {
            removal.problems.push(format!("a registry entry: {e}"));
        }
    }
    if let Err(e) = remove_file(&machine.shortcut_path()) {
        removal.problems.push(format!("the Start-menu shortcut: {e}"));
    }
    let layout = machine.layout();
    // Only this account's claim: another account's stays, and so does the folder it's in.
    if our_claim(layout).is_some() {
        if let Err(e) = remove_file(&layout.host_account()) {
            removal.problems.push(format!("{}: {e}", layout.host_account().display()));
        }
        let _ = fs::remove_dir(layout.shared());
    }
    // Setup's own window may still be open on it, during an undo: setup then removes it as it exits.
    let _ = remove_dir(layout.setup_window());
    let data_result = match keep {
        Keep::Nothing => remove_dir(layout.data()),
        Keep::Logs => remove_all_but(layout.data(), &layout.logs()),
        Keep::Earnings => remove_all_but(layout.data(), &layout.earnings()),
    };
    if let Err(e) = data_result {
        removal.problems.push(format!("{}: {e}", layout.data().display()));
    }
    match running.filter(|program| program.starts_with(layout.programs())) {
        Some(program) => {
            if let Ok(entries) = fs::read_dir(layout.programs()) {
                for entry in entries.filter_map(Result::ok) {
                    let path = entry.path();
                    if program.starts_with(&path) {
                        continue;
                    }
                    let result = if path.is_dir() { remove_dir(&path) } else { remove_file(&path) };
                    if let Err(e) = result {
                        removal.problems.push(format!("{}: {e}", path.display()));
                    }
                }
            }
            removal.leftover = Some(program.to_owned());
        }
        None => {
            if let Err(e) = remove_dir(layout.programs()) {
                removal.problems.push(format!("{}: {e}", layout.programs().display()));
            }
        }
    }
    removal
}

/// Deletes `path`, a file or a folder this program still has open, once the program has exited: tried every two seconds or so,
/// for about twenty.
#[cfg(windows)]
pub fn remove_after_exit(path: &Path) {
    use std::os::windows::process::CommandExt;
    /// `CREATE_NO_WINDOW`.
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let path = path.display();
    // Raw, because `cmd` doesn't read quotes escaped as Rust escapes them.
    let _ = std::process::Command::new("cmd")
        .raw_arg(format!(
            "/d /s /c \"for /l %i in (1,1,10) do if exist \"{path}\" (ping 127.0.0.1 -n 3 & rd /s /q \"{path}\" & del /f /q \"{path}\")\""
        ))
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .creation_flags(CREATE_NO_WINDOW)
        .spawn();
}

/// Whether anything of ours is left: the folders, the registry entries, the shortcut or a distribution.
#[must_use]
pub fn leftovers(machine: &dyn Machine) -> Vec<String> {
    let mut left = Vec::new();
    let layout = machine.layout();
    for folder in [layout.data(), layout.programs(), layout.setup_window()] {
        if folder.exists() {
            left.push(folder.display().to_string());
        }
    }
    let registry = machine.registry();
    if registry.get(RUN_KEY, RUN_VALUE).is_some() {
        left.push("the Run entry".to_owned());
    }
    if registry.get(RUNONCE_KEY, RUNONCE_VALUE).is_some() {
        left.push("the RunOnce entry".to_owned());
    }
    if registry.get(UNINSTALL_KEY, "UninstallString").is_some() {
        left.push("the Uninstall entry".to_owned());
    }
    if registry.get(PROTOCOL_KEY, "URL Protocol").is_some() {
        left.push("the idleo: address".to_owned());
    }
    if machine.shortcut_path().exists() {
        left.push("the Start-menu shortcut".to_owned());
    }
    if our_claim(layout).is_some() {
        left.push(layout.host_account().display().to_string());
    }
    if let Ok(ours) = Wsl::new(machine.wsl_runner()).ours() {
        left.extend(ours);
    }
    left
}

fn remove_file(path: &Path) -> io::Result<()> {
    match fs::remove_file(path) {
        Err(e) if e.kind() != io::ErrorKind::NotFound => Err(e),
        _ => Ok(()),
    }
}

/// Everything in `folder` except `kept`.
fn remove_all_but(folder: &Path, kept: &Path) -> io::Result<()> {
    let Ok(entries) = fs::read_dir(folder) else { return Ok(()) };
    let mut first_error = None;
    for entry in entries.filter_map(Result::ok) {
        let path = entry.path();
        if path == kept {
            continue;
        }
        let result = if path.is_dir() { remove_dir(&path) } else { remove_file(&path) };
        if let Err(e) = result {
            first_error.get_or_insert(e);
        }
    }
    first_error.map_or(Ok(()), Err)
}

fn remove_dir(path: &Path) -> io::Result<()> {
    match fs::remove_dir_all(path) {
        Err(e) if e.kind() != io::ErrorKind::NotFound => Err(e),
        _ => Ok(()),
    }
}

/// A machine for tests: a temporary folder as `%LOCALAPPDATA%` (and the Start menu), an in-memory registry and a
/// fake `wsl.exe`.
#[cfg(any(test, feature = "fakes"))]
pub mod fake {
    use std::path::{Path, PathBuf};

    use super::Machine;
    use crate::paths::Layout;
    use crate::registry::{MemoryRegistry, Registry};
    use crate::wsl::Runner;
    use crate::wsl::fake::FakeWsl;

    /// The fake machine.
    pub struct FakeMachine {
        /// The fake `%LOCALAPPDATA%` and Start menu.
        pub root: tempfile::TempDir,
        /// The app's folders under it.
        pub layout: Layout,
        /// The registry.
        pub registry: MemoryRegistry,
        /// `wsl.exe`.
        pub wsl: FakeWsl,
    }

    impl FakeMachine {
        /// A machine with WSL ready and nothing installed.
        ///
        /// # Panics
        /// If a temporary folder can't be made.
        #[must_use]
        pub fn new() -> Self {
            let root = tempfile::tempdir().expect("a temporary folder");
            let layout = Layout::under(&root.path().join("Local"));
            Self { root, layout, registry: MemoryRegistry::default(), wsl: FakeWsl::ready() }
        }
    }

    impl Default for FakeMachine {
        fn default() -> Self {
            Self::new()
        }
    }

    impl Machine for FakeMachine {
        fn layout(&self) -> &Layout {
            &self.layout
        }

        fn registry(&self) -> &dyn Registry {
            &self.registry
        }

        fn wsl_runner(&self) -> &dyn Runner {
            &self.wsl
        }

        fn shortcut_path(&self) -> PathBuf {
            self.root.path().join("Start Menu").join("Programs").join("IdleO.lnk")
        }

        fn create_shortcut(&self, link: &Path, target: &Path, arguments: &str) -> std::io::Result<()> {
            std::fs::create_dir_all(link.parent().expect("a folder"))?;
            std::fs::write(link, format!("{} {arguments}", target.display()))
        }
    }
}

/// The real machine: the signed-in user's folders and registry, `wsl.exe`, and the Start menu.
#[cfg(windows)]
pub struct SystemMachine {
    layout: Layout,
    registry: crate::registry::UserRegistry,
    runner: crate::wsl::SystemRunner,
}

#[cfg(windows)]
impl SystemMachine {
    /// This user's machine.
    #[must_use]
    pub fn new() -> Self {
        Self { layout: Layout::for_user(), registry: crate::registry::UserRegistry, runner: crate::wsl::SystemRunner }
    }
}

#[cfg(windows)]
impl Default for SystemMachine {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(windows)]
impl Machine for SystemMachine {
    fn layout(&self) -> &Layout {
        &self.layout
    }

    fn registry(&self) -> &dyn Registry {
        &self.registry
    }

    fn wsl_runner(&self) -> &dyn Runner {
        &self.runner
    }

    fn shortcut_path(&self) -> PathBuf {
        let roaming = std::env::var_os("APPDATA")
            .map_or_else(|| self.layout.data().join("..").join("..").join("Roaming"), PathBuf::from);
        roaming.join("Microsoft").join("Windows").join("Start Menu").join("Programs").join("IdleO.lnk")
    }

    fn create_shortcut(&self, link: &Path, target: &Path, arguments: &str) -> io::Result<()> {
        agent_windows::create_shortcut(link, target, arguments, APP_USER_MODEL_ID)
    }
}

/// Every program of the app, as file names, for building and checking zips.
#[must_use]
pub fn program_files() -> Vec<String> {
    paths::PROGRAMS.iter().map(|name| paths::exe(name)).collect()
}

#[cfg(test)]
mod tests {
    use super::fake::FakeMachine;
    use super::*;
    use crate::apps::Apps;

    fn installed(machine: &FakeMachine) {
        let layout = machine.layout();
        fs::create_dir_all(layout.programs()).unwrap();
        let apps = Apps::new(layout.clone());
        apps.install_zip(&crate::apps::tests::app_zip(machine.root.path(), "0.2.0"), "0.2.0").unwrap();
        apps.set_current("0.2.0").unwrap();
        fs::copy(apps.program("0.2.0", paths::LAUNCHER_EXE), layout.launcher()).unwrap();
        fs::create_dir_all(layout.agent_dir()).unwrap();
        fs::write(layout.agent_config(), "[control_plane]\n").unwrap();
        register(machine, "0.2.0", 12_000).unwrap();
        machine.registry().set(RUNONCE_KEY, RUNONCE_VALUE, &Value::Text("x".into())).unwrap();
        Wsl::new(machine.wsl_runner()).import("IdleO-0.1.0", Path::new("/disk"), Path::new("/t")).unwrap();
        claim(machine, "Asha").unwrap();
    }

    #[test]
    fn one_laptop_hosts_from_one_windows_account() {
        let asha = FakeMachine::new();
        installed(&asha);
        let mut ravi = FakeMachine::new();
        ravi.layout = ravi.layout.clone().sharing_with(asha.layout());
        assert_eq!(another_account(&asha), None, "the account that hosts can repair");
        assert_eq!(another_account(&ravi).as_deref(), Some("Asha"));

        // Another account's uninstall or undo leaves the claim alone.
        let _ = remove_all(&ravi, None);
        assert_eq!(another_account(&ravi).as_deref(), Some("Asha"));
        assert!(leftovers(&ravi).is_empty(), "another account's claim isn't ravi's leftover");

        // Asha's uninstall frees the laptop, and leaves the shared folder empty and gone.
        let _ = remove_all(&asha, None);
        assert_eq!(another_account(&ravi), None);
        assert!(!asha.layout().shared().exists());
    }

    #[test]
    fn an_account_deleted_without_uninstalling_frees_the_laptop() {
        let asha = FakeMachine::new();
        installed(&asha);
        let mut ravi = FakeMachine::new();
        ravi.layout = ravi.layout.clone().sharing_with(asha.layout());
        // Windows removed Asha's profile, and her data folder with it.
        fs::remove_dir_all(asha.layout().data()).unwrap();
        assert_eq!(another_account(&ravi), None);
        fs::create_dir_all(ravi.layout().data()).unwrap();
        claim(&ravi, "Ravi").unwrap();
        assert_eq!(another_account(&asha).as_deref(), Some("Ravi"));
    }

    #[test]
    fn registering_writes_what_settings_shows() {
        let machine = FakeMachine::new();
        installed(&machine);
        assert!(is_installed(&machine));
        let registry = machine.registry();
        assert_eq!(registry.get(RUN_KEY, RUN_VALUE).unwrap(), run_command(machine.layout()));
        assert_eq!(registry.get(UNINSTALL_KEY, "DisplayName").as_deref(), Some("IdleO"));
        assert!(registry.get(UNINSTALL_KEY, "UninstallString").unwrap().ends_with("\" uninstall"));
        assert_eq!(registry.get(UNINSTALL_KEY, "NoModify").as_deref(), Some("1"));
        assert!(machine.shortcut_path().exists());
    }

    #[test]
    fn removing_leaves_nothing_of_ours_and_never_touches_the_owners_distribution() {
        let machine = FakeMachine::new();
        machine.wsl.add_foreign("Ubuntu");
        installed(&machine);
        fs::create_dir_all(machine.layout().setup_window().join("EBWebView")).unwrap();
        assert_eq!(leftovers(&machine).iter().filter(|left| left.contains("WebView")).count(), 1);
        let removal = remove_all(&machine, None);
        assert_eq!(removal.problems, Vec::<String>::new());
        assert_eq!(removal.distros, ["IdleO-0.1.0"]);
        assert_eq!(leftovers(&machine), Vec::<String>::new());
        assert!(machine.registry.is_empty());
        assert_eq!(Wsl::new(machine.wsl_runner()).list().unwrap(), ["Ubuntu"]);
    }

    #[test]
    fn the_running_launcher_is_left_for_later() {
        let machine = FakeMachine::new();
        installed(&machine);
        let launcher = machine.layout().launcher();
        let removal = remove_all(&machine, Some(&launcher));
        assert_eq!(removal.leftover.as_deref(), Some(launcher.as_path()));
        assert!(launcher.exists());
        assert!(!machine.layout().app_dir("0.2.0").exists());
        assert!(!machine.layout().data().exists());
        fs::remove_dir_all(machine.layout().programs()).unwrap();
        assert_eq!(leftovers(&machine), Vec::<String>::new());
    }

    #[test]
    fn the_idleo_address_opens_the_launcher_and_goes_with_the_uninstall() {
        let machine = FakeMachine::new();
        installed(&machine);
        let command = machine.registry().get(&format!(r"{PROTOCOL_KEY}\shell\open\command"), "").unwrap();
        assert!(command.ends_with("\" open \"%1\""), "{command}");
        assert!(command.contains("idleo-launcher"));
        assert_eq!(machine.registry().get(PROTOCOL_KEY, "URL Protocol").as_deref(), Some(""));
        assert_eq!(leftovers(&machine).iter().filter(|left| left.contains("idleo: address")).count(), 1);
        let _ = remove_all(&machine, None);
        assert!(machine.registry.is_empty(), "{:?}", machine.registry.snapshot());
    }

    #[test]
    fn start_with_windows_is_the_run_entry() {
        let machine = FakeMachine::new();
        installed(&machine);
        assert!(starts_with_windows(&machine));
        set_start_with_windows(&machine, false).unwrap();
        assert!(!starts_with_windows(&machine));
        set_start_with_windows(&machine, false).unwrap();
        set_start_with_windows(&machine, true).unwrap();
        assert_eq!(machine.registry().get(RUN_KEY, RUN_VALUE).unwrap(), run_command(machine.layout()));
    }

    /// What an uninstall says it removes is everything setup and the app ever put on the laptop; if a new thing is written
    /// there it must be listed (and removed) here.
    #[test]
    fn the_uninstall_lists_everything_it_removes_and_the_earnings_history_only_when_it_isnt_kept() {
        let machine = FakeMachine::new();
        installed(&machine);
        let all = inventory(&machine, false).join("\n");
        for expected in [
            "programs",
            "tray icon",
            "Start-menu item",
            "when Windows starts",
            "idleo: address",
            "settings",
            "log files",
            "Downloads",
            "IdleO-0.1.0",
            "this Windows account hosts",
            "earnings history",
        ] {
            assert!(all.contains(expected), "{expected:?} isn't in\n{all}");
        }
        assert!(!inventory(&machine, true).join("\n").contains("earnings history"));
    }

    #[test]
    fn keeping_the_earnings_history_removes_everything_else() {
        let machine = FakeMachine::new();
        installed(&machine);
        let layout = machine.layout();
        fs::create_dir_all(layout.earnings()).unwrap();
        fs::write(layout.earnings().join("history.json"), "{}").unwrap();
        fs::create_dir_all(layout.logs()).unwrap();
        fs::write(layout.logs().join("hostd.log"), "x").unwrap();
        fs::write(layout.agent_dir().join("settings.toml"), "x").unwrap();
        let removal = remove_all_keeping(&machine, None, Keep::Earnings);
        assert_eq!(removal.problems, Vec::<String>::new());
        assert!(layout.earnings().join("history.json").exists());
        assert!(!layout.logs().exists() && !layout.agent_dir().exists() && !layout.programs().exists());
        assert!(machine.registry.is_empty());
    }

    #[test]
    fn removing_with_nothing_installed_is_fine() {
        let machine = FakeMachine::new();
        machine.wsl.state().version = None;
        let removal = remove_all(&machine, None);
        assert!(removal.problems.is_empty(), "{:?}", removal.problems);
    }
}
