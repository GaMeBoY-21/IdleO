//! How much memory Windows gives its Linux side, which is all a job can have: half the laptop's, unless its owner's
//! `.wslconfig` says otherwise. Only the job runner can say, in its hello; what it last said is kept here and on disk, so it's
//! known before the distribution is next up. We never change `.wslconfig`.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};

/// The file it's kept in, in the data folder.
const FILE: &str = "linux-memory-mb";

/// What the runner last said, in MB.
#[derive(Debug, Default)]
pub struct LinuxMemory {
    file: Option<PathBuf>,
    mb: AtomicU64,
}

impl LinuxMemory {
    /// What was kept in `data_dir`, and where what's said next is kept.
    #[must_use]
    pub fn kept_in(data_dir: &Path) -> Arc<Self> {
        let file = data_dir.join(FILE);
        let mb = std::fs::read_to_string(&file).ok().and_then(|text| text.trim().parse().ok()).unwrap_or(0);
        Arc::new(Self { file: Some(file), mb: AtomicU64::new(mb) })
    }

    /// The runner said `mb`; 0, which an older runner says, is no news.
    pub fn record(&self, mb: u64) {
        if mb == 0 || self.mb.swap(mb, Ordering::Relaxed) == mb {
            return;
        }
        if let Some(file) = &self.file
            && let Err(e) = std::fs::write(file, mb.to_string())
        {
            tracing::warn!(error = %e, "couldn't keep how much memory Linux has");
        }
    }

    /// In MB, once the runner has ever said.
    #[must_use]
    pub fn mb(&self) -> Option<u64> {
        Some(self.mb.load(Ordering::Relaxed)).filter(|mb| *mb > 0)
    }
}
