//! What a job may ask of the Linux kernel it shares with the rest of the laptop (ADR 0081): our own seccomp profile
//! (`agent/distro/seccomp.json`, built into this program) and no user namespaces in this distribution.
//!
//! Both are checked by what they contain before every container, as the network rules are ([`crate::sandbox`]): a profile on
//! disk that isn't this runner's is written again and read back once, and a kernel setting that isn't 0 is set again and read
//! back; a job starts only if they're right then.

use std::io::Write as _;
use std::os::unix::fs::{DirBuilderExt as _, OpenOptionsExt as _};
use std::path::Path;

const PROFILE: &str = include_str!("../../distro/seccomp.json");
/// Where `nerdctl` reads the profile for each container: memory-backed, and only root can write there.
pub const PROFILE_PATH: &str = "/run/idleo/seccomp.json";
/// How many user namespaces may be made. One gives an ordinary user root's powers inside it, and with them reach into parts of
/// the kernel nobody without them can touch. Nothing of ours makes one.
const USER_NAMESPACES: &str = "/proc/sys/user/max_user_namespaces";

/// The profile for this machine's processor, and only it: a program for another (a 32-bit one on a laptop) is refused.
#[must_use]
pub fn profile() -> String {
    let arch = if cfg!(target_arch = "aarch64") { "SCMP_ARCH_AARCH64" } else { "SCMP_ARCH_X86_64" };
    PROFILE.replace("@ARCH@", arch)
}

/// Makes sure the profile on disk is this runner's and that nobody can make a user namespace, putting each right once.
///
/// # Errors
/// What still isn't right, in words for the host's self-test and the session's log.
pub fn ready() -> Result<(), String> {
    profile_ready(Path::new(PROFILE_PATH))?;
    user_namespaces_off(Path::new(USER_NAMESPACES))
}

fn profile_ready(path: &Path) -> Result<(), String> {
    let wanted = profile();
    let right = || std::fs::read_to_string(path).is_ok_and(|found| found == wanted);
    if right() {
        return Ok(());
    }
    tracing::warn!("the seccomp profile isn't this runner's; writing it again");
    write_whole(path, &wanted).map_err(|e| format!("the seccomp profile can't be written: {e}"))?;
    if right() {
        Ok(())
    } else {
        Err("the seccomp profile isn't this runner's, even after writing it again".to_owned())
    }
}

/// In one step, so a container starting beside it never reads half of it.
fn write_whole(path: &Path, text: &str) -> std::io::Result<()> {
    let folder = path.parent().unwrap_or(Path::new("/"));
    std::fs::DirBuilder::new().recursive(true).mode(0o755).create(folder)?;
    let new = folder.join(format!(".seccomp-{}", uuid::Uuid::now_v7()));
    let mut file = std::fs::OpenOptions::new().write(true).create_new(true).mode(0o600).open(&new)?;
    file.write_all(text.as_bytes())?;
    std::fs::rename(&new, path)
}

fn user_namespaces_off(setting: &Path) -> Result<(), String> {
    let off = || std::fs::read_to_string(setting).is_ok_and(|found| found.trim() == "0");
    if off() {
        return Ok(());
    }
    std::fs::write(setting, "0").map_err(|e| format!("user namespaces can't be turned off: {e}"))?;
    if off() { Ok(()) } else { Err("user namespaces are still allowed after turning them off".to_owned()) }
}
