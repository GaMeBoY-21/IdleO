//! Where the Windows app lives (ADR 0033): everything per user, so nothing needs admin rights after setup.
//!
//! - Programs: `%LOCALAPPDATA%\Programs\IdleO\`: `idleo-launcher.exe`, `current` (the version that runs), and one
//!   `app-<version>\` folder per installed version (two at most).
//! - Data: `%LOCALAPPDATA%\IdleO\`: `agent\` (the agent's config, identity and settings), `updates\` (downloads),
//!   `setup\` (setup's progress), `wsl\<distro version>\` (our distribution's disk), `update-state.json`, `logs\`.
//! - Shared by every Windows account on the laptop: `%ProgramData%\IdleO\host-account.json`, which account hosts here
//!   (one laptop hosts from one account; [`crate::install::another_account`]).
//!
//! [`Layout::under`] puts the same tree under any folder, which is how the tests on the Mac run the setup, the launcher
//! and the updater against a fake disk.

use std::path::{Path, PathBuf};

/// The agent's console program.
pub const AGENT_EXE: &str = "idleo-agent";
/// The agent as the background host, with no console window.
pub const HOSTD_EXE: &str = "idleo-hostd";
/// The tray icon.
pub const TRAY_EXE: &str = "idleo-tray";
/// The launcher: starts and watches the others, runs update trials and uninstalls.
pub const LAUNCHER_EXE: &str = "idleo-launcher";
/// The one download.
pub const SETUP_EXE: &str = "IdleO-Setup";
/// The five programs in an app zip.
pub const PROGRAMS: [&str; 5] = [AGENT_EXE, HOSTD_EXE, TRAY_EXE, LAUNCHER_EXE, SETUP_EXE];

/// A program's file name on this system: `idleo-agent.exe` on Windows.
#[must_use]
pub fn exe(name: &str) -> String {
    format!("{name}{}", std::env::consts::EXE_SUFFIX)
}

/// The folder of setup's window in `%TEMP%`.
const SETUP_WINDOW: &str = "IdleO-Setup-WebView";

/// The app's folders.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Layout {
    programs: PathBuf,
    data: PathBuf,
    shared: PathBuf,
    setup_window: PathBuf,
}

impl Layout {
    /// The signed-in user's folders: under `%LOCALAPPDATA%` on Windows. Elsewhere (development only) under
    /// `~/Library/Application Support/IdleO-app` on macOS and `~/.local/share/idleo-app` on Linux.
    #[must_use]
    pub fn for_user() -> Self {
        if cfg!(windows) {
            let local = std::env::var_os("LOCALAPPDATA").map_or_else(
                || {
                    let profile = std::env::var_os("USERPROFILE").unwrap_or_else(|| r"C:\Users\Default".into());
                    PathBuf::from(profile).join("AppData").join("Local")
                },
                PathBuf::from,
            );
            let shared =
                std::env::var_os("ProgramData").map_or_else(|| PathBuf::from(r"C:\ProgramData"), PathBuf::from);
            Self {
                shared: shared.join(crate::PRODUCT),
                setup_window: std::env::temp_dir().join(SETUP_WINDOW),
                ..Self::under(&local)
            }
        } else {
            let home = PathBuf::from(std::env::var_os("HOME").unwrap_or_else(|| "/".into()));
            let base = if cfg!(target_os = "macos") {
                home.join("Library/Application Support/IdleO-app")
            } else {
                home.join(".local/share/idleo-app")
            };
            Self::under(&base)
        }
    }

    /// The same tree under `root`, as `%LOCALAPPDATA%` would hold it, with the folder every account shares beside it.
    #[must_use]
    pub fn under(root: &Path) -> Self {
        Self {
            programs: root.join("Programs").join(crate::PRODUCT),
            data: root.join(crate::PRODUCT),
            shared: root.join("ProgramData").join(crate::PRODUCT),
            setup_window: root.join("Temp").join(SETUP_WINDOW),
        }
    }

    /// Where setup's window keeps its browser profile: in `%TEMP%`, not beside the program (which may be in Downloads), nor in
    /// our own folders (which an undo removes while the window is open).
    #[must_use]
    pub fn setup_window(&self) -> &Path {
        &self.setup_window
    }

    /// The folder every Windows account on the laptop shares: `%ProgramData%\IdleO`.
    #[must_use]
    pub fn shared(&self) -> &Path {
        &self.shared
    }

    /// This tree with `other`'s shared folder: two Windows accounts of one laptop, in the tests.
    #[cfg(any(test, feature = "fakes"))]
    #[must_use]
    pub fn sharing_with(self, other: &Self) -> Self {
        Self { shared: other.shared.clone(), ..self }
    }

    /// Which account hosts on this laptop: written by setup, removed by the uninstall that removes that account's IdleO.
    #[must_use]
    pub fn host_account(&self) -> PathBuf {
        self.shared.join("host-account.json")
    }

    /// `…\Programs\IdleO`.
    #[must_use]
    pub fn programs(&self) -> &Path {
        &self.programs
    }

    /// `…\IdleO`.
    #[must_use]
    pub fn data(&self) -> &Path {
        &self.data
    }

    /// The launcher, outside the version folders, so the Run entry and shortcuts never change.
    #[must_use]
    pub fn launcher(&self) -> PathBuf {
        self.programs.join(exe(LAUNCHER_EXE))
    }

    /// A newer launcher staged by an update, moved into place at the launcher's next start.
    #[must_use]
    pub fn launcher_staged(&self) -> PathBuf {
        self.programs.join(exe(&format!("{LAUNCHER_EXE}.new")))
    }

    /// The launcher a self-update replaced, deleted at the start after.
    #[must_use]
    pub fn launcher_old(&self) -> PathBuf {
        self.programs.join(exe(&format!("{LAUNCHER_EXE}.old")))
    }

    /// The file naming the version that runs.
    #[must_use]
    pub fn current_file(&self) -> PathBuf {
        self.programs.join("current")
    }

    /// One installed version's folder.
    #[must_use]
    pub fn app_dir(&self, version: &str) -> PathBuf {
        self.programs.join(format!("app-{version}"))
    }

    /// The agent's folder: `agent.toml`, `ca-root.pem`, its identity and `settings.toml`.
    #[must_use]
    pub fn agent_dir(&self) -> PathBuf {
        self.data.join("agent")
    }

    /// The agent's config file.
    #[must_use]
    pub fn agent_config(&self) -> PathBuf {
        self.agent_dir().join("agent.toml")
    }

    /// Downloads, kept until installed.
    #[must_use]
    pub fn updates(&self) -> PathBuf {
        self.data.join("updates")
    }

    /// Setup's own folder: its progress, and its copy of itself across a restart.
    #[must_use]
    pub fn setup_dir(&self) -> PathBuf {
        self.data.join("setup")
    }

    /// Setup's progress, so a re-run or a restart picks up where it stopped.
    #[must_use]
    pub fn setup_state(&self) -> PathBuf {
        self.setup_dir().join("state.json")
    }

    /// Where a distro version's disk lives.
    #[must_use]
    pub fn wsl_dir(&self, distro_version: &str) -> PathBuf {
        self.data.join("wsl").join(distro_version)
    }

    /// An update's trial (see [`crate::update_state`]).
    #[must_use]
    pub fn update_state(&self) -> PathBuf {
        self.data.join("update-state.json")
    }

    /// The version an update installed lately, for the window's "Updated to".
    #[must_use]
    pub fn updated_note(&self) -> PathBuf {
        self.data.join("updated.json")
    }

    /// The earnings history kept for the window while IdleO can't be reached; the uninstaller asks before removing it.
    #[must_use]
    pub fn earnings(&self) -> PathBuf {
        self.data.join("earnings")
    }

    /// Where the crash loop watch writes what it saw (the launcher's), for the tray's "problem" state.
    #[must_use]
    pub fn crash_report(&self) -> PathBuf {
        self.data.join("crash-loop.json")
    }

    /// The programs' log files.
    #[must_use]
    pub fn logs(&self) -> PathBuf {
        self.data.join("logs")
    }
}

/// Whether `folder` is kept somewhere other than this laptop's own disk: on a network share (`\\server\…`), or inside a
/// folder `OneDrive` keeps in step with the cloud (`synced`, from Windows' `OneDrive…` variables). A WSL disk can't live on a
/// share, and one inside `OneDrive` would be uploaded as it changes.
#[must_use]
pub fn kept_elsewhere(folder: &Path, synced: &[PathBuf]) -> bool {
    let text = folder.to_string_lossy();
    let network = text.starts_with(r"\\?\UNC\")
        || (text.starts_with(r"\\") && !text.starts_with(r"\\?\") && !text.starts_with(r"\\.\"));
    let lower = text.to_lowercase();
    network
        || synced.iter().filter(|root| !root.as_os_str().is_empty()).any(|root| {
            let root = root.to_string_lossy().to_lowercase();
            let root = root.trim_end_matches(['\\', '/']);
            lower == root || lower.starts_with(&format!("{root}\\")) || lower.starts_with(&format!("{root}/"))
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_folder_on_a_share_or_inside_onedrive_is_kept_elsewhere_and_the_usual_one_is_not() {
        let onedrive =
            [PathBuf::from(r"C:\Users\Asha Rao\OneDrive"), PathBuf::from(r"C:\Users\Asha Rao\OneDrive - Acme")];
        assert!(!kept_elsewhere(Path::new(r"C:\Users\Asha Rao\AppData\Local\IdleO"), &onedrive));
        assert!(
            !kept_elsewhere(Path::new(r"C:\Users\Ásha Rāo 日本\AppData\Local\IdleO"), &onedrive),
            "letters of any language"
        );
        assert!(kept_elsewhere(Path::new(r"C:\Users\Asha Rao\OneDrive\AppData\Local\IdleO"), &onedrive));
        assert!(
            kept_elsewhere(Path::new(r"c:\users\asha rao\onedrive - acme\Local\IdleO"), &onedrive),
            "as Windows compares, ignoring case"
        );
        assert!(
            !kept_elsewhere(Path::new(r"C:\Users\Asha Rao\OneDriveBackup\IdleO"), &onedrive),
            "a folder that only starts the same"
        );
        assert!(kept_elsewhere(Path::new(r"\\fileserver\profiles\asha\AppData\Local\IdleO"), &[]));
        assert!(kept_elsewhere(Path::new(r"\\?\UNC\fileserver\profiles\IdleO"), &[]));
        assert!(!kept_elsewhere(Path::new(r"\\?\C:\Users\Asha\AppData\Local\IdleO"), &[]), "a long local path");
        assert!(
            !kept_elsewhere(Path::new(r"C:\Users\Asha\AppData\Local\IdleO"), &[PathBuf::new()]),
            "an empty variable"
        );
    }

    #[test]
    fn the_tree_is_the_same_under_any_root() {
        let layout = Layout::under(Path::new("/fake/Local"));
        assert_eq!(layout.programs(), Path::new("/fake/Local/Programs/IdleO"));
        assert_eq!(layout.data(), Path::new("/fake/Local/IdleO"));
        assert_eq!(layout.app_dir("0.2.0"), Path::new("/fake/Local/Programs/IdleO/app-0.2.0"));
        assert_eq!(layout.agent_config(), Path::new("/fake/Local/IdleO/agent/agent.toml"));
        assert_eq!(layout.wsl_dir("0.1.0"), Path::new("/fake/Local/IdleO/wsl/0.1.0"));
        assert_eq!(layout.host_account(), Path::new("/fake/Local/ProgramData/IdleO/host-account.json"));
    }
}
