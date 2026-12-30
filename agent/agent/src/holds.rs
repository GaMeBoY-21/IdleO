//! The emergency stop and planned maintenance (ADR 0107), kept in the data folder: a stop made with no internet, or before a
//! restart, still holds.

use std::path::{Path, PathBuf};

use idleo_release::channel::Holds;

const FILE: &str = "holds.json";

fn path(dir: &Path) -> PathBuf {
    dir.join(FILE)
}

/// What is kept. A file that can't be read is an emergency stop that may have been lost, so it counts as one.
#[must_use]
pub fn load(dir: &Path) -> Holds {
    match std::fs::read(path(dir)) {
        Ok(bytes) => serde_json::from_slice(&bytes).unwrap_or_else(|e| {
            tracing::warn!(error = %e, "holds.json isn't valid: counting it as an emergency stop");
            Holds { emergency_stopped: true, ..Holds::default() }
        }),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Holds::default(),
        Err(e) => {
            tracing::warn!(error = %e, "holds.json couldn't be read: counting it as an emergency stop");
            Holds { emergency_stopped: true, ..Holds::default() }
        }
    }
}

/// Keeps them, whole or not at all.
///
/// # Errors
/// If the file can't be written.
pub fn save(dir: &Path, holds: &Holds) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    let temporary = dir.join(format!("{FILE}.tmp"));
    std::fs::write(&temporary, serde_json::to_vec(holds)?)?;
    std::fs::rename(temporary, path(dir))
}
