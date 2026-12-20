//! The owner's other Linux apps on this laptop (ADR 0081), in `other-linux.json` in the agent's folder: the distributions WSL runs
//! on the same kernel as ours, as the last self-test found them, and the ones their owner has been told about. Their names stay on
//! the laptop, for setup and the IdleO window; the control plane gets the count.

use std::path::Path;

use serde::{Deserialize, Serialize};

const FILE: &str = "other-linux.json";

/// What is known about them.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct OtherLinux {
    /// Their names, as Windows lists them.
    #[serde(default)]
    pub names: Vec<String>,
    /// The names the owner has been told about, in setup.
    #[serde(default)]
    pub told: Vec<String>,
}

impl OtherLinux {
    /// What the agent's folder `dir` says; nothing known without the file.
    #[must_use]
    pub fn load(dir: &Path) -> Self {
        std::fs::read(dir.join(FILE)).ok().and_then(|bytes| serde_json::from_slice(&bytes).ok()).unwrap_or_default()
    }

    /// Whether there's one its owner hasn't been told about.
    #[must_use]
    pub fn untold(&self) -> bool {
        self.names.iter().any(|name| !self.told.contains(name))
    }

    /// Saves it: a temporary file, then a rename.
    ///
    /// # Errors
    /// If it can't be written.
    pub fn save(&self, dir: &Path) -> std::io::Result<()> {
        std::fs::create_dir_all(dir)?;
        let temporary = dir.join(format!("{FILE}.tmp"));
        std::fs::write(&temporary, serde_json::to_vec_pretty(self)?)?;
        std::fs::rename(&temporary, dir.join(FILE))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_was_told_survives_and_only_a_new_app_is_news() {
        let dir = tempfile::tempdir().unwrap();
        let mut known = OtherLinux::load(dir.path());
        assert!(!known.untold(), "nothing there, nothing to tell");
        known.names = vec!["Ubuntu".to_owned()];
        assert!(known.untold());
        known.told.clone_from(&known.names);
        known.save(dir.path()).unwrap();
        let mut known = OtherLinux::load(dir.path());
        assert!(!known.untold());
        known.names.push("docker-desktop".to_owned());
        assert!(known.untold());
    }
}
