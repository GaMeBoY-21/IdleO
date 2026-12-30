//! The operating system, as `Hello` reports it.

use std::path::Path;

use agent_proto::v1::{MachineInfo, OperatingSystem};
use idleo_release::settings::Limits;

/// This build's operating system. macOS is for development only: a production control plane
/// refuses it, because a Mac has no NVIDIA GPU to rent out.
#[must_use]
pub fn os() -> OperatingSystem {
    if cfg!(windows) {
        OperatingSystem::Windows
    } else if cfg!(target_os = "linux") {
        OperatingSystem::Linux
    } else if cfg!(target_os = "macos") {
        OperatingSystem::Macos
    } else {
        OperatingSystem::Unspecified
    }
}

/// What the machine is made of, as `Hello` reports it: its processor, its memory, the disk that holds `data_dir`, and how much
/// memory a job gets, with what Linux has of it (`linux_mb`) and the disk limit its owner set; and whether its runner gives a job the renter's secrets (ADR 0088). What can't be read is left empty, which the control plane shows as "Not reported".
#[must_use]
pub fn machine(
    data_dir: &Path,
    limits: &Limits,
    linux_mb: Option<u64>,
    takes_job_secrets: bool,
    takes_input_pieces: bool,
) -> MachineInfo {
    let fits = |mb: u64| u32::try_from(mb).unwrap_or(u32::MAX);
    let memory = total_memory_mb();
    let (cpu_name, cpu_cores) = processor().unwrap_or_default();
    MachineInfo {
        cpu_name,
        cpu_cores,
        memory_mb: memory.map_or(0, fits),
        disk_mb: crate::disk::size_bytes(data_dir).map_or(0, |bytes| fits(bytes / (1024 * 1024))),
        // Zero would say the laptop isn't known, which is no limit.
        job_memory_mb: memory.map_or(0, |total| fits(limits.memory_to_offer_mb(total, linux_mb).max(1))),
        takes_job_secrets,
        takes_input_pieces,
        linux_memory_mb: linux_mb.map_or(0, fits),
        disk_limit_gb: limits.max_disk_gb,
    }
}

/// The processor's name and its number of cores.
#[cfg(windows)]
fn processor() -> Option<(String, u32)> {
    Some((agent_windows::processor_name().ok()?, agent_windows::processor_cores().unwrap_or(0)))
}

/// The processor's name and its number of cores.
#[cfg(not(windows))]
fn processor() -> Option<(String, u32)> {
    None
}

/// The laptop's memory, in MB, where it can be read (Windows); the host's memory limit counts only then.
#[must_use]
pub fn total_memory_mb() -> Option<u64> {
    #[cfg(windows)]
    {
        agent_windows::total_memory_mb().ok().filter(|mb| *mb > 0)
    }
    #[cfg(not(windows))]
    {
        None
    }
}

/// The operating system's name and version, for example `Windows 11 26100` or
/// `Ubuntu 24.04.1 LTS (kernel 6.8.0-45-generic)`.
#[must_use]
pub fn os_version() -> String {
    version().unwrap_or_else(|| std::env::consts::OS.to_owned())
}

#[cfg(windows)]
fn version() -> Option<String> {
    let build = agent_windows::windows_build().ok()?;
    // Windows 11 still reports "Windows 10" in its product name; the build number tells them apart.
    let name = if build >= 22_000 { "Windows 11" } else { "Windows 10" };
    Some(format!("{name} {build}"))
}

#[cfg(target_os = "linux")]
fn version() -> Option<String> {
    let release = std::fs::read_to_string("/etc/os-release").ok()?;
    let name = release.lines().find_map(|line| line.strip_prefix("PRETTY_NAME="))?.trim_matches('"').to_owned();
    match std::fs::read_to_string("/proc/sys/kernel/osrelease") {
        Ok(kernel) => Some(format!("{name} (kernel {})", kernel.trim())),
        Err(_) => Some(name),
    }
}

#[cfg(target_os = "macos")]
fn version() -> Option<String> {
    let plist = std::fs::read_to_string("/System/Library/CoreServices/SystemVersion.plist").ok()?;
    let after = plist.split("<key>ProductVersion</key>").nth(1)?;
    let version = after.split("<string>").nth(1)?.split("</string>").next()?;
    Some(format!("macOS {version}"))
}

#[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
fn version() -> Option<String> {
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_version_names_the_system() {
        let version = os_version();
        if cfg!(windows) {
            assert!(version.starts_with("Windows "), "{version}");
        }
        if cfg!(target_os = "macos") {
            assert!(version.starts_with("macOS "), "{version}");
        }
    }
}
