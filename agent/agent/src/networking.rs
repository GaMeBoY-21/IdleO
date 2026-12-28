//! Whether WSL is on the network the sandbox was built for (ADR 0089). In mirrored networking Linux has the laptop's own
//! addresses and shares `127.0.0.1` with Windows, which our rules weren't proven on. Setup refuses it
//! ([`idleo_release::wsl::is_mirrored`]), and an owner can turn it on afterwards, so the running agent looks too: at `.wslconfig`
//! every minute, and once for each change of it at what WSL says it's running, since WSL reads the file only as it starts. While
//! it's mirrored the laptop takes no new job, and its owner sees setup's own words; a job already running finishes.

use std::path::PathBuf;
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use idleo_release::wsl::{self, Runner, Wsl};

/// How often the running agent looks at `.wslconfig`.
pub const LOOK_EVERY: Duration = Duration::from_mins(1);
/// How many looks pass before WSL is asked again, when it said mirrored or nothing: asking starts our distribution, which is
/// otherwise woken only for a job.
const LOOKS_BETWEEN_ASKS: u32 = 5;
/// How long a look may take: `wsl.exe` can hang.
const LOOK_WITHIN: Duration = Duration::from_secs(30);

/// What a look found, and the line that says so.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Found {
    /// The laptop takes no new job.
    pub mirrored: bool,
    /// Why, for the log.
    pub why: String,
}

/// What WSL last said it's running.
#[derive(Debug, Default)]
struct Asked {
    /// The `.wslconfig` it was asked about; `None` before the first time, and when the file couldn't be read.
    config: Option<String>,
    /// Its answer, if it gave one.
    mode: Option<String>,
    /// Looks to go before it may be asked about the same file again.
    wait: u32,
}

/// Looks at `.wslconfig` and at WSL.
pub struct Guard {
    profile: PathBuf,
    wsl: Wsl<Arc<dyn Runner>>,
    distro: Option<String>,
    asked: Mutex<Asked>,
}

impl Guard {
    /// The guard for the owner whose user folder is `profile`; `distro` is our distribution, if one is installed.
    #[must_use]
    pub fn new(profile: PathBuf, runner: Arc<dyn Runner>, distro: Option<String>) -> Self {
        Self { profile, wsl: Wsl::new(runner), distro, asked: Mutex::default() }
    }

    /// What `.wslconfig` alone says, without waiting for WSL. One that can't be read counts as mirrored: a job never runs on a
    /// guess.
    #[must_use]
    pub fn configured(&self) -> Found {
        by_file(&wsl::read_wslconfig(&self.profile).map(Option::unwrap_or_default))
    }

    /// Looks at the file and, where the file doesn't settle it, at what WSL is running.
    #[must_use]
    pub fn look(&self) -> Found {
        let config = wsl::read_wslconfig(&self.profile).map(Option::unwrap_or_default);
        let file = by_file(&config);
        if file.mirrored && config.is_ok() {
            // WSL may have started with it: once it's taken out, only WSL's own word, or a restart of the laptop, clears it.
            *self.asked.lock().unwrap_or_else(PoisonError::into_inner) =
                Asked { config: config.ok(), mode: Some(wsl::MIRRORED.to_owned()), wait: 0 };
            return file;
        }
        match self.running(config.as_deref().ok()) {
            Some(mode) if mode == wsl::MIRRORED => {
                Found { mirrored: true, why: "WSL is still running mirrored networking, until it restarts".to_owned() }
            }
            Some(mode) => Found { mirrored: false, why: format!("WSL runs {mode} networking") },
            None => file,
        }
    }

    /// The mode WSL says it's running (`wslinfo --networking-mode`), asked once for each `.wslconfig`: its answer holds until the
    /// file changes, and mirrored until it says another. `None` when it can't say.
    fn running(&self, config: Option<&str>) -> Option<String> {
        let distro = self.distro.as_deref()?;
        {
            let mut asked = self.asked.lock().unwrap_or_else(PoisonError::into_inner);
            let same = config.is_some() && asked.config.as_deref() == config;
            if same && asked.mode.as_deref().is_some_and(|mode| mode != wsl::MIRRORED) {
                return asked.mode.clone();
            }
            if asked.config.as_deref() == config && asked.wait > 0 {
                asked.wait -= 1;
                return asked.mode.clone();
            }
            // Written before it's asked, so an answer that never comes isn't waited for at every look.
            let mode = asked.mode.take().filter(|mode| mode == wsl::MIRRORED);
            *asked = Asked { config: config.map(str::to_owned), mode, wait: LOOKS_BETWEEN_ASKS };
        }
        let output = self.wsl.exec(distro, "wslinfo", &["--networking-mode"]).ok().filter(wsl::Output::ok);
        let said = output.map(|output| output.stdout.trim().to_lowercase()).filter(|mode| !mode.is_empty());
        let mut asked = self.asked.lock().unwrap_or_else(PoisonError::into_inner);
        if said.is_some() {
            asked.mode = said;
        }
        asked.mode.clone()
    }
}

fn by_file(config: &std::io::Result<String>) -> Found {
    match config {
        Ok(text) if wsl::is_mirrored(text) => {
            Found { mirrored: true, why: ".wslconfig sets networkingMode=mirrored".to_owned() }
        }
        Ok(_) => Found { mirrored: false, why: ".wslconfig doesn't set mirrored networking".to_owned() },
        Err(e) => Found { mirrored: true, why: format!(".wslconfig couldn't be read: {e}") },
    }
}

/// Looks now, then every minute, and tells the host each time.
pub async fn watch(guard: Arc<Guard>, host: Arc<crate::host::Host>) {
    loop {
        let looking = Arc::clone(&guard);
        match tokio::time::timeout(LOOK_WITHIN, tokio::task::spawn_blocking(move || looking.look())).await {
            Ok(Ok(found)) => {
                if found.mirrored != host.mirrored_network() {
                    tracing::info!(mirrored = found.mirrored, why = %found.why, "whether WSL's network lets this laptop take jobs has changed");
                }
                host.set_mirrored_network(found.mirrored);
            }
            Ok(Err(_)) => return,
            Err(_) => tracing::warn!("WSL didn't say which network it runs in time; what was last found stands"),
        }
        tokio::time::sleep(LOOK_EVERY).await;
    }
}

#[cfg(test)]
mod tests {
    use idleo_release::wsl::fake::FakeWsl;

    use super::*;

    const DISTRO: &str = "IdleO-0.1.0";
    const ASK: &str = "wslinfo --networking-mode";

    /// A laptop set up on WSL's usual network, its user folder, and its WSL.
    fn laptop() -> (Guard, tempfile::TempDir, FakeWsl) {
        let (profile, wsl) = (tempfile::tempdir().unwrap(), FakeWsl::ready());
        wsl.state().distros.insert(DISTRO.to_owned(), String::new());
        runs(&wsl, "nat");
        let guard = Guard::new(profile.path().to_owned(), Arc::new(wsl.clone()), Some(DISTRO.to_owned()));
        (guard, profile, wsl)
    }

    fn runs(wsl: &FakeWsl, mode: &str) {
        wsl.state().exec.insert("wslinfo".to_owned(), (0, format!("{mode}\n")));
    }

    fn sets(profile: &tempfile::TempDir, mode: &str) {
        std::fs::write(profile.path().join(".wslconfig"), format!("[wsl2]\nnetworkingMode={mode}\n")).unwrap();
    }

    fn asks(wsl: &FakeWsl) -> usize {
        wsl.state().calls.iter().filter(|call| call.contains(ASK)).count()
    }

    #[test]
    fn mirrored_set_after_setup_stops_new_jobs_at_the_next_look() {
        let (guard, profile, wsl) = laptop();
        assert!(!guard.look().mirrored && !guard.look().mirrored);
        assert_eq!(asks(&wsl), 1, "WSL is asked once for a file that doesn't change");
        sets(&profile, "mirrored");
        assert!(guard.configured().mirrored);
        assert!(guard.look().mirrored, "before WSL has even restarted into it");
    }

    #[test]
    fn set_back_to_nat_takes_jobs_again_only_once_wsl_runs_it() {
        let (guard, profile, wsl) = laptop();
        sets(&profile, "mirrored");
        runs(&wsl, "mirrored");
        assert!(guard.look().mirrored);
        sets(&profile, "nat");
        let found = guard.look();
        assert!(found.mirrored && found.why.contains("until it restarts"), "{found:?}");
        runs(&wsl, "nat");
        let looks = (1..=100).find(|_| !guard.look().mirrored).unwrap();
        assert_eq!(looks, LOOKS_BETWEEN_ASKS + 1, "our distribution isn't started every minute to ask");
        assert!(!guard.look().mirrored);
    }

    #[test]
    fn a_file_that_cant_be_read_takes_jobs_only_when_wsl_itself_says_its_usual_network() {
        let (guard, profile, _) = laptop();
        std::fs::create_dir(profile.path().join(".wslconfig")).unwrap();
        assert!(guard.configured().mirrored, "never on a guess");
        assert!(!guard.look().mirrored, "WSL says nat");

        let (guard, profile, wsl) = laptop();
        std::fs::create_dir(profile.path().join(".wslconfig")).unwrap();
        wsl.state().exec.insert("wslinfo".to_owned(), (1, String::new()));
        let found = guard.look();
        assert!(found.mirrored && found.why.contains("couldn't be read"), "{found:?}");
    }

    #[test]
    fn the_file_decides_when_wsl_cant_say() {
        let (guard, profile, wsl) = laptop();
        wsl.state().exec.insert("wslinfo".to_owned(), (127, "wslinfo: not found".to_owned()));
        assert!(!guard.look().mirrored);
        sets(&profile, "mirrored");
        assert!(guard.look().mirrored);
        sets(&profile, "nat");
        assert!(
            (0..20).all(|_| guard.look().mirrored),
            "WSL may still run it, so only its word or a restart clears it"
        );
    }
}
