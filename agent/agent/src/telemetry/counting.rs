//! Only the GPUs that may host (ADR 0085): a machine's older or smaller NVIDIA cards are never linked, reported or given
//! a job, whatever put the agent on it.

use idleo_release::cards::{self, Standing};

use super::{GpuError, GpuInfo, GpuReading, GpuSource};

/// Another source's GPUs, without the ones that may not host.
pub struct CountingGpus {
    all: Box<dyn GpuSource>,
    counting: Vec<String>,
    visible: Option<String>,
}

impl CountingGpus {
    /// The GPUs of `all` that may host.
    ///
    /// # Errors
    /// If they can't be read, or none may host.
    pub fn new(all: Box<dyn GpuSource>) -> Result<Self, GpuError> {
        let gpus = all.gpus()?;
        let mut counting: Vec<(usize, &GpuInfo)> = gpus.iter().enumerate().filter(|(_, gpu)| counts(gpu)).collect();
        if counting.is_empty() {
            let found: Vec<String> = gpus
                .iter()
                .map(|gpu| format!("{} ({} MB, CUDA {})", gpu.name, gpu.vram_mb, gpu.compute_capability))
                .collect();
            return Err(GpuError(format!(
                "no NVIDIA card here can host: it takes a GTX 16, an RTX 20 or anything newer with {} GB or more; found {}",
                cards::least_memory_gb(),
                found.join(", ")
            )));
        }
        // The largest first: it's the one the control plane matches jobs to.
        counting.sort_by_key(|(_, gpu)| std::cmp::Reverse(gpu.vram_mb));
        let visible =
            (gpus.len() > 1).then(|| counting.iter().map(|(index, _)| index.to_string()).collect::<Vec<_>>().join(","));
        let counting = counting.into_iter().map(|(_, gpu)| gpu.uuid.clone()).collect();
        Ok(Self { all, counting, visible })
    }

    /// The cards a job may see, as `CUDA_VISIBLE_DEVICES` in PCI order, the largest first; `None` on a machine with one card,
    /// where there's nothing to choose.
    #[must_use]
    pub fn visible(&self) -> Option<&str> {
        self.visible.as_deref()
    }
}

fn counts(gpu: &GpuInfo) -> bool {
    cards::standing(gpu.vram_mb, &gpu.compute_capability) == Standing::Counts
}

impl GpuSource for CountingGpus {
    fn gpus(&self) -> Result<Vec<GpuInfo>, GpuError> {
        let mut gpus = self.all.gpus()?;
        gpus.retain(|gpu| self.counting.contains(&gpu.uuid));
        Ok(gpus)
    }

    fn read(&self) -> Result<Vec<GpuReading>, GpuError> {
        let mut readings = self.all.read()?;
        readings.retain(|reading| self.counting.contains(&reading.uuid));
        Ok(readings)
    }

    fn detail(&self, uuid: &str) -> Option<crate::telemetry::GpuDetail> {
        self.counting.iter().any(|counting| counting == uuid).then(|| self.all.detail(uuid)).flatten()
    }
}
