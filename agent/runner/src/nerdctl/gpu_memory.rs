//! The GPU between sessions (ADR 0081): describing it to a container, marking it used, and clearing its memory.

use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use super::{Nerdctl, SELF_CHECK_IMAGE, run, set_mode};
use crate::gpu;

/// How long describing the GPU may take: it asks the Windows driver, which answers in a fraction of a second.
const DESCRIBE_LIMIT: Duration = Duration::from_secs(30);
/// The scrub program, in the GPU-check image.
const SCRUB: &str = "/usr/local/bin/idleo-gpu-scrub";
/// What the scrub's container is called.
const SCRUB_NAME: &str = "gpu-scrub";

impl Nerdctl {
    /// The file that says a session has had the GPU since it was last cleared.
    fn gpu_used_mark(&self) -> PathBuf {
        self.paths.state.join("gpu-used")
    }

    pub(super) fn mark_gpu_used(&self) -> Result<(), String> {
        std::fs::write(self.gpu_used_mark(), b"a session has had the GPU since its memory was last cleared\n")
            .map_err(|e| format!("it can't be noted that the GPU is in use: {e}"))
    }

    /// Writes this machine's description of the GPU, cut down to what a job needs, where `nerdctl` reads it. Made for every
    /// container, since an update of the Windows driver moves its files.
    pub(super) async fn describe_gpu() -> Result<gpu::Narrowed, String> {
        let out = run("nvidia-ctk", &["--quiet", "cdi", "generate", "--format", "json"], None, DESCRIBE_LIMIT).await?;
        if !out.ok {
            return Err(out.why("describing the GPU"));
        }
        let narrowed = gpu::narrow(&out.stdout)?;
        if !narrowed.dropped.is_empty() {
            tracing::warn!(dropped = ?narrowed.dropped, "NVIDIA describes more than a job needs; it isn't given");
        }
        let folder = Path::new(gpu::CDI_FOLDER);
        std::fs::create_dir_all(folder).map_err(|e| format!("the GPU's description can't be written: {e}"))?;
        set_mode(folder, 0o755)?;
        let new = folder.join(".nvidia.json.new");
        std::fs::write(&new, &narrowed.spec)
            .and_then(|()| std::fs::rename(&new, folder.join("nvidia.json")))
            .map_err(|e| format!("the GPU's description can't be written: {e}"))?;
        Ok(narrowed)
    }

    /// Clears the GPU's memory if a session has had it since the last time, and returns a line about the last clearing that no
    /// session's log has told yet.
    pub(super) async fn clear_gpu_if_used(&self) -> Result<Option<String>, String> {
        let mut told = self.gpu.lock().await;
        if self.gpu_used_mark().exists() {
            *told = Some(self.clear_gpu_now().await?);
        }
        Ok(told.take())
    }

    /// Clears it now, whoever had it: for the self-test.
    pub(super) async fn clear_gpu_again(&self) -> Result<String, String> {
        let _one_at_a_time = self.gpu.lock().await;
        self.clear_gpu_now().await
    }

    async fn clear_gpu_now(&self) -> Result<String, String> {
        if self.gpu_held.load(Ordering::SeqCst) > 0 {
            return Err("a session is still using the GPU".to_owned());
        }
        let began = Instant::now();
        let probe = self.probe(SCRUB_NAME, SELF_CHECK_IMAGE, SCRUB, Vec::new(), true).await?;
        let bytes = gpu::cleared(&probe.stdout)?;
        if probe.exit_code != 0 {
            return Err(format!("the scrub ended with {} after clearing {bytes} bytes", probe.exit_code));
        }
        match std::fs::remove_file(self.gpu_used_mark()) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => {
                return Err(format!("it can't be noted that the GPU is clear: {e}"));
            }
            _ => {}
        }
        let line = format!(
            "the GPU's memory was cleared before this session: {} MiB in {:.1} s",
            bytes >> 20,
            began.elapsed().as_secs_f64()
        );
        tracing::info!(bytes, took_ms = began.elapsed().as_millis(), "the GPU's memory is cleared");
        Ok(line)
    }
}
