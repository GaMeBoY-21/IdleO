//! What IdleO uses on the laptop's disk, and Clean up (ADR 0107). Only our own folders and our own distribution are ever
//! touched: leftover downloads and job files are deleted, job images no job needs are removed by care, and the Linux
//! space's disk, which Windows never makes smaller by itself, is written out afresh.
//!
//! Shrinking is export, remove, import, with no admin rights. A note on disk says where it got to, so that a laptop that
//! loses power half way through puts the Linux space back at the agent's next start ([`Space::recover`]).

use std::path::{Path, PathBuf};
use std::sync::Arc;

use idleo_release::channel::DiskUse;
use idleo_release::paths::Layout;
use idleo_release::wsl::{Runner, Wsl};
use serde::{Deserialize, Serialize};

use crate::limits::folder_bytes;

/// Free space wanted beside the copy's own size before the disk is written out afresh.
const SPARE_BYTES: u64 = 2 * 1024 * 1024 * 1024;

#[derive(Debug, Serialize, Deserialize)]
struct Note {
    name: String,
    version: String,
    /// The copy is whole, so the distribution may have been removed.
    exported: bool,
}

/// Our folders and our distribution on this laptop.
pub struct Space {
    pub layout: Layout,
    pub runner: Arc<dyn Runner>,
    /// The distribution's version, which names it and its folder.
    pub version: String,
    /// The free bytes on the volume holding a path.
    pub free_bytes: fn(&Path) -> std::io::Result<u64>,
}

impl Space {
    fn name(&self) -> String {
        idleo_release::manifest::distro_name(&self.version)
    }

    fn wsl(&self) -> Wsl<Arc<dyn Runner>> {
        Wsl::new(Arc::clone(&self.runner))
    }

    fn shrinking(&self) -> PathBuf {
        self.layout.data().join("shrink")
    }

    fn job_files(&self) -> PathBuf {
        self.layout.agent_dir().join("work")
    }

    /// What each part uses now.
    #[must_use]
    pub fn measure(&self) -> DiskUse {
        let mb = |folder: &Path| folder_bytes(folder) / (1024 * 1024);
        DiskUse {
            linux_mb: mb(&self.layout.data().join("wsl")),
            downloads_mb: mb(&self.layout.updates()) + mb(&self.shrinking()),
            job_files_mb: mb(&self.job_files()),
            logs_mb: mb(&self.layout.logs()),
            app_mb: mb(self.layout.programs()),
            ..DiskUse::default()
        }
    }

    /// Deletes what's left over: downloads already installed (the caller says none is waiting) and job files (no job is
    /// running).
    pub fn delete_leftovers(&self) {
        for folder in [self.layout.updates(), self.job_files()] {
            let Ok(entries) = std::fs::read_dir(&folder) else { continue };
            for entry in entries.filter_map(Result::ok) {
                let path = entry.path();
                let gone = if path.is_dir() { std::fs::remove_dir_all(&path) } else { std::fs::remove_file(&path) };
                if let Err(error) = gone {
                    tracing::warn!(%error, path = %path.display(), "a leftover couldn't be deleted");
                }
            }
        }
    }

    /// Writes the Linux space's disk out afresh, so that it takes only what its files need. Blocking, and only while
    /// nothing runs there.
    ///
    /// # Errors
    /// If there isn't room for the copy, or WSL fails. The distribution is there afterwards, or comes back at
    /// [`Space::recover`].
    pub fn shrink(&self) -> Result<(), String> {
        let name = self.name();
        let used = folder_bytes(&self.layout.wsl_dir(&self.version));
        let free = (self.free_bytes)(self.layout.data()).map_err(|e| e.to_string())?;
        if free < used.saturating_add(SPARE_BYTES) {
            return Err("there isn't enough free space for a copy while it's made smaller".to_owned());
        }
        let folder = self.shrinking();
        std::fs::create_dir_all(&folder).map_err(|e| e.to_string())?;
        let copy = folder.join("linux.tar");
        let note = |exported| {
            let note = Note { name: name.clone(), version: self.version.clone(), exported };
            let text = serde_json::to_string(&note).map_err(|e| e.to_string())?;
            std::fs::write(folder.join("note.json"), text).map_err(|e| e.to_string())
        };
        note(false)?;
        let wsl = self.wsl();
        let _ = wsl.terminate(&name);
        let removed = wsl.export(&name, &copy).and_then(|()| {
            note(true).map_err(idleo_release::wsl::WslError::NotFound)?;
            wsl.unregister(&name)
        });
        if let Err(error) = removed {
            let _ = std::fs::remove_dir_all(&folder);
            return Err(error.to_string());
        }
        wsl.import(&name, &self.layout.wsl_dir(&self.version), &copy).map_err(|e| e.to_string())?;
        let _ = std::fs::remove_dir_all(&folder);
        Ok(())
    }

    /// Finishes or clears up a shrink that was cut short. Blocking; before anything uses the distribution.
    pub fn recover(&self) {
        let folder = self.shrinking();
        let Some(note) = std::fs::read_to_string(folder.join("note.json"))
            .ok()
            .and_then(|text| serde_json::from_str::<Note>(&text).ok())
        else {
            return;
        };
        let wsl = self.wsl();
        let Ok(registered) = wsl.ours() else { return };
        if note.exported && !registered.contains(&note.name) {
            let copy = folder.join("linux.tar");
            if let Err(error) = wsl.import(&note.name, &self.layout.wsl_dir(&note.version), &copy) {
                tracing::error!(%error, "IdleO's Linux space couldn't be put back; trying again at the next start");
                return;
            }
        }
        let _ = std::fs::remove_dir_all(&folder);
    }
}

#[cfg(test)]
mod tests {
    use idleo_release::wsl::fake::FakeWsl;

    use super::*;

    /// The one thing here that removes anything that matters: the distribution is always put back.
    #[test]
    fn a_shrink_cut_short_after_the_removal_puts_the_linux_space_back() {
        let root = tempfile::tempdir().unwrap();
        let fake = FakeWsl::ready();
        let space = Space {
            layout: Layout::under(root.path()),
            runner: Arc::new(fake.clone()),
            version: "0.1.0".to_owned(),
            free_bytes: |_| Ok(u64::MAX),
        };
        let name = space.name();
        space.wsl().import(&name, &space.layout.wsl_dir("0.1.0"), Path::new("t")).unwrap();

        fake.state().import_error = Some("no room".to_owned());
        assert!(space.shrink().is_err());
        assert_eq!(space.wsl().ours().unwrap(), Vec::<String>::new());

        fake.state().import_error = None;
        space.recover();
        assert_eq!(space.wsl().ours().unwrap(), vec![name]);
        assert!(!space.shrinking().exists(), "the copy is gone");

        space.shrink().unwrap();
        assert_eq!(space.wsl().ours().unwrap().len(), 1);
    }
}
