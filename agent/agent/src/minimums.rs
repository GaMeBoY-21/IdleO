//! Whether this laptop's Windows and NVIDIA driver have the security fixes a job must not run without (ADR 0088).
//!
//! The rule and the app's own list are [`idleo_release::minimums`]. This keeps the newest signed list the control plane sent,
//! as [`crate::blocklist`] keeps the blocklist, and looks at the laptop with it: as the agent starts, once a day, and the
//! moment a newer list arrives. While something is too old the laptop takes no new job, and its owner sees one sentence and one
//! button; a job already running finishes.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use agent_proto::v1::{OutOfDate, UpdateHostMinimums};
use idleo_release::blocklist::{BlocklistError, is_newer};
use idleo_release::minimums::{Minimums, Standing, WindowsVersion};
use time::OffsetDateTime;

use crate::telemetry::GpuSource;

const FILE: &str = "host-minimums.json";
const SIGNATURE: &str = "host-minimums.json.sig";

/// How often the running agent looks again: Windows and the driver update without telling it.
pub const LOOK_EVERY: Duration = Duration::from_hours(24);
/// How often it looks while something is too old, so hosting carries on soon after the update.
pub const LOOK_AGAIN: Duration = Duration::from_mins(1);

/// Reads which Windows this is.
pub type ReadWindows = Box<dyn Fn() -> Result<WindowsVersion, String> + Send + Sync>;
/// Checks a list against its signature and reads it.
pub type Verify = Box<dyn Fn(&[u8], &[u8]) -> Result<Minimums, BlocklistError> + Send + Sync>;

/// What a look found: how each stands, and the line that says so.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Found {
    /// The Windows build and revision.
    pub windows: (Standing, String),
    /// The NVIDIA driver.
    pub driver: (Standing, String),
}

impl Found {
    /// What must be updated before the laptop takes a job: Windows first, since its update can bring a driver too.
    #[must_use]
    pub fn out_of_date(&self) -> OutOfDate {
        if !self.windows.0.is_current() {
            OutOfDate::Windows
        } else if self.driver.0.is_current() {
            OutOfDate::Unspecified
        } else {
            OutOfDate::NvidiaDriver
        }
    }
}

/// The minimums in force on this laptop, and what they are held against.
pub struct Guard {
    dir: PathBuf,
    in_force: Mutex<Minimums>,
    windows: ReadWindows,
    gpus: Arc<dyn GpuSource>,
    verify: Verify,
    /// Wakes [`watch`] for a look before its time.
    look_now: tokio::sync::Notify,
}

impl Guard {
    /// The guard for the agent whose data is in `dir`: the app's own list, raised by the last good one it kept.
    #[must_use]
    pub fn open(dir: &Path, windows: ReadWindows, gpus: Arc<dyn GpuSource>) -> Self {
        Self::with_verifier(dir, windows, gpus, Box::new(Minimums::verify_with_baked_key))
    }

    /// As [`Self::open`], verifying with `verify`.
    #[must_use]
    pub fn with_verifier(dir: &Path, windows: ReadWindows, gpus: Arc<dyn GpuSource>, verify: Verify) -> Self {
        let kept = std::fs::read(dir.join(FILE))
            .ok()
            .zip(std::fs::read(dir.join(SIGNATURE)).ok())
            .and_then(|(file, signature)| verify(&file, &signature).ok());
        let own = Minimums::built_in();
        let in_force = kept.map_or_else(|| own.clone(), |kept| own.raised_by(&kept));
        Self {
            dir: dir.to_owned(),
            in_force: Mutex::new(in_force),
            windows,
            gpus,
            verify,
            look_now: tokio::sync::Notify::new(),
        }
    }

    /// The version of the list in force: what Hello tells the control plane.
    #[must_use]
    pub fn version(&self) -> String {
        self.in_force.lock().unwrap_or_else(PoisonError::into_inner).version().to_owned()
    }

    /// Takes the control plane's list if it verifies, says what it is and is newer than the one in force; keeps it. Returns
    /// whether it changed anything.
    ///
    /// # Errors
    /// Why it was refused: its signature, its version, or that it couldn't be kept.
    pub fn offer(&self, update: &UpdateHostMinimums) -> Result<bool, String> {
        let newer = (self.verify)(&update.minimums, &update.signature).map_err(|e| e.to_string())?;
        if newer.version() != update.version {
            return Err(format!("the message says {} but the list is {}", update.version, newer.version()));
        }
        let mut in_force = self.in_force.lock().unwrap_or_else(PoisonError::into_inner);
        if !is_newer(newer.version(), in_force.version()) {
            return Ok(false);
        }
        // The signature first and the list second, each whole or not at all; a pair that doesn't match is not read back.
        for (name, bytes) in [(SIGNATURE, &update.signature), (FILE, &update.minimums)] {
            let partial = self.dir.join(format!("{name}.partial"));
            std::fs::write(&partial, bytes)
                .and_then(|()| std::fs::rename(&partial, self.dir.join(name)))
                .map_err(|e| format!("the list couldn't be kept: {e}"))?;
        }
        *in_force = Minimums::built_in().raised_by(&newer);
        Ok(true)
    }

    /// Has [`watch`] look at once: a newer list came.
    pub fn look_now(&self) {
        self.look_now.notify_one();
    }

    /// Looks at the laptop. What can't be read counts as out of date: a job never runs on a guess.
    #[must_use]
    pub fn look(&self) -> Found {
        let minimums = self.in_force.lock().unwrap_or_else(PoisonError::into_inner).clone();
        let windows = match (self.windows)() {
            Ok(version) => {
                let standing = minimums.windows(&version, OffsetDateTime::now_utc().date());
                let line = said(&format!("Windows {version}"), &standing);
                (standing, line)
            }
            Err(e) => (Standing::Unsupported, format!("the Windows version couldn't be read: {e}")),
        };
        // One driver drives every card, but a fix can reach GeForce and workstation cards in different versions of it.
        let gpus = self.gpus.gpus().unwrap_or_default();
        let standings = gpus.iter().map(|gpu| (minimums.driver(&gpu.driver_version, &gpu.name), gpu));
        let worst = standings.reduce(|worst, next| if worst.0.is_current() { next } else { worst });
        let driver = match worst {
            Some((standing, gpu)) => {
                let line = said(&format!("NVIDIA driver {}", gpu.driver_version), &standing);
                (standing, line)
            }
            None => (Standing::Unsupported, "NVML found no GPU on Windows".to_owned()),
        };
        Found { windows, driver }
    }
}

fn said(what: &str, standing: &Standing) -> String {
    match standing {
        Standing::Current => format!("{what} has the fixes it must have"),
        Standing::TooOld(least) => format!("{what} is missing security fixes: at least {least}"),
        Standing::Unsupported => format!("{what} gets no security fixes we know of"),
    }
}

/// Reads which Windows this is from its registry.
#[cfg(windows)]
pub fn this_windows() -> ReadWindows {
    Box::new(|| {
        let (build, revision, edition, client) = agent_windows::windows_version().map_err(|e| e.to_string())?;
        Ok(WindowsVersion { build, revision, edition, client })
    })
}

/// Looks now, then every day, or every minute while something is too old, and the moment a newer list came; tells the host each
/// time.
pub async fn watch(guard: Arc<Guard>, host: Arc<crate::host::Host>) {
    loop {
        let looking = Arc::clone(&guard);
        let Ok(found) = tokio::task::spawn_blocking(move || looking.look()).await else { return };
        let out_of_date = found.out_of_date();
        if out_of_date != host.out_of_date() {
            tracing::info!(windows = %found.windows.1, driver = %found.driver.1, "whether this laptop may take jobs has changed");
        }
        host.set_out_of_date(out_of_date);
        let next = if out_of_date == OutOfDate::Unspecified { LOOK_EVERY } else { LOOK_AGAIN };
        // A newer list or the time: either way, look.
        let _ = tokio::time::timeout(next, guard.look_now.notified()).await;
    }
}

#[cfg(test)]
mod tests {
    use ed25519_dalek::{Signer, SigningKey};
    use std::sync::atomic::{AtomicU32, Ordering};

    use super::*;
    use crate::telemetry::{FakeGpus, FakeModel};

    /// A guard over a laptop at the app's own minimums, whose Windows revision the test moves.
    fn guard(dir: &Path, key: &SigningKey) -> (Guard, Arc<AtomicU32>) {
        let laptop = Minimums::built_in().a_current_windows();
        let revision = Arc::new(AtomicU32::new(laptop.revision));
        let read = Arc::clone(&revision);
        let windows: ReadWindows =
            Box::new(move || Ok(WindowsVersion { revision: read.load(Ordering::SeqCst), ..laptop.clone() }));
        let public = key.verifying_key().to_bytes();
        let verify: Verify = Box::new(move |bytes, signature| Minimums::verify(bytes, signature, &public));
        (Guard::with_verifier(dir, windows, Arc::new(FakeGpus::new(1, &FakeModel::default())), verify), revision)
    }

    fn raised(key: &SigningKey, version: &str) -> UpdateHostMinimums {
        let windows = Minimums::built_in().a_current_windows();
        let list = format!(
            r#"{{"version":"{version}","windows":[{{"build":{},"revision":{},"home":"2099-01-01","business":"2099-01-01","sources":["https://example.org"]}}],"drivers":[]}}"#,
            windows.build,
            windows.revision + 100
        );
        UpdateHostMinimums {
            version: version.to_owned(),
            signature: key.sign(list.as_bytes()).to_bytes().to_vec(),
            minimums: list.into_bytes(),
        }
    }

    #[test]
    fn a_laptop_at_the_minimums_is_current_and_one_update_behind_is_not() {
        let dir = tempfile::tempdir().unwrap();
        let (guard, revision) = guard(dir.path(), &SigningKey::from_bytes(&[3; 32]));
        assert_eq!(guard.look().windows.0, Standing::Current);
        revision.fetch_sub(1, Ordering::SeqCst);
        let found = guard.look();
        assert_eq!(found.out_of_date(), OutOfDate::Windows);
        assert!(found.windows.1.contains("missing security fixes: at least"), "{}", found.windows.1);
    }

    #[test]
    fn a_signed_newer_list_counts_at_once_and_after_a_restart_and_nothing_else_does() {
        let dir = tempfile::tempdir().unwrap();
        let key = SigningKey::from_bytes(&[3; 32]);
        let (held, _) = guard(dir.path(), &key);
        let built_in = held.version();

        let forged = raised(&SigningKey::from_bytes(&[4; 32]), "2099-01-01");
        assert!(held.offer(&forged).unwrap_err().contains("signature"));
        let lying = UpdateHostMinimums { version: "2099-02-02".to_owned(), ..raised(&key, "2099-01-01") };
        assert!(held.offer(&lying).unwrap_err().contains("the message says"));
        assert_eq!(held.offer(&raised(&key, "2020-01-01")), Ok(false), "older than the app's own");
        assert_eq!((held.version(), held.look().windows.0), (built_in, Standing::Current));

        assert_eq!(held.offer(&raised(&key, "2099-01-01")), Ok(true));
        assert_eq!(held.offer(&raised(&key, "2099-01-01")), Ok(false), "a resend");
        for guard in [held, guard(dir.path(), &key).0] {
            assert_eq!(guard.version(), "2099-01-01");
            assert_eq!(guard.look().out_of_date(), OutOfDate::Windows);
        }
    }

    #[test]
    fn what_cant_be_read_is_never_taken_as_current() {
        let dir = tempfile::tempdir().unwrap();
        let unreadable: ReadWindows = Box::new(|| Err("access denied".to_owned()));
        let guard = Guard::open(dir.path(), unreadable, Arc::new(FakeGpus::new(0, &FakeModel::default())));
        let found = guard.look();
        assert!(!found.windows.0.is_current() && !found.driver.0.is_current(), "{found:?}");
    }
}
