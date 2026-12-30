use std::ffi::{OsStr, c_void};
use std::fs::File;
use std::io;
use std::os::windows::ffi::OsStrExt;
use std::os::windows::io::{FromRawHandle, RawHandle};
use std::path::Path;
use std::time::Duration;

use windows::Win32::Foundation::{ERROR_SUCCESS, HLOCAL, LocalFree};
use windows::Win32::Security::Authorization::{
    ConvertSidToStringSidW, ConvertStringSecurityDescriptorToSecurityDescriptorW, GetNamedSecurityInfoW,
    SDDL_REVISION_1, SE_FILE_OBJECT,
};
use windows::Win32::Security::{
    ACCESS_ALLOWED_ACE, ACE_HEADER, ACL, DACL_SECURITY_INFORMATION, GetAce, GetSecurityDescriptorControl,
    INHERITED_ACE, PSECURITY_DESCRIPTOR, PSID, SE_DACL_PROTECTED, SECURITY_ATTRIBUTES,
};
use windows::Win32::Storage::FileSystem::{
    CREATE_NEW, CreateFileW, FILE_ATTRIBUTE_NORMAL, FILE_GENERIC_WRITE, FILE_SHARE_NONE, GetDiskFreeSpaceExW,
};
use windows::Win32::System::Performance::{QueryPerformanceCounter, QueryPerformanceFrequency};
use windows::Win32::System::Registry::{
    HKEY, HKEY_LOCAL_MACHINE, KEY_QUERY_VALUE, RRF_RT_REG_DWORD, RRF_RT_REG_SZ, RegCloseKey, RegGetValueW,
    RegOpenKeyExW,
};
use windows::Win32::System::SystemInformation::{
    GetLogicalProcessorInformation, GetTickCount, GlobalMemoryStatusEx, MEMORYSTATUSEX, RelationProcessorCore,
    SYSTEM_LOGICAL_PROCESSOR_INFORMATION,
};
use windows::Win32::UI::Input::KeyboardAndMouse::{GetLastInputInfo, LASTINPUTINFO};
use windows::core::{PCWSTR, PWSTR};

pub(crate) fn wide(text: impl AsRef<OsStr>) -> Vec<u16> {
    text.as_ref().encode_wide().chain(std::iter::once(0)).collect()
}

/// Bytes this user may still write on the volume holding `path`, from `GetDiskFreeSpaceExW`, which counts quotas.
///
/// # Errors
/// If Windows can't say, for example when `path` doesn't exist.
pub fn free_disk_space(path: &Path) -> io::Result<u64> {
    let name = wide(path);
    let mut available = 0u64;
    // SAFETY: `name` is a NUL-terminated UTF-16 string that outlives the call, and `available` is a valid, writable
    // u64; the two other outputs are optional and left out.
    unsafe { GetDiskFreeSpaceExW(PCWSTR(name.as_ptr()), Some(&raw mut available), None, None) }
        .map_err(io::Error::other)?;
    Ok(available)
}

/// The size, in bytes, of the volume holding `path`.
///
/// # Errors
/// If Windows can't say.
pub fn disk_size(path: &Path) -> io::Result<u64> {
    let name = wide(path);
    let mut size = 0u64;
    // SAFETY: `name` is a NUL-terminated UTF-16 string that outlives the call, and `size` is a valid, writable u64; the two
    // other outputs are optional and left out.
    unsafe { GetDiskFreeSpaceExW(PCWSTR(name.as_ptr()), None, Some(&raw mut size), None) }.map_err(io::Error::other)?;
    Ok(size)
}

/// Time since the last keyboard or mouse input in this session.
///
/// # Errors
/// If Windows can't say.
pub fn idle_time() -> io::Result<Duration> {
    let mut info = LASTINPUTINFO { cbSize: u32::try_from(size_of::<LASTINPUTINFO>()).unwrap_or(8), dwTime: 0 };
    // SAFETY: `info` is a valid, writable LASTINPUTINFO with cbSize set, as the API requires.
    let ok = unsafe { GetLastInputInfo(&raw mut info) };
    if !ok.as_bool() {
        return Err(io::Error::last_os_error());
    }
    // SAFETY: GetTickCount takes no arguments and has no preconditions.
    let now = unsafe { GetTickCount() };
    Ok(idle_since(now, info.dwTime))
}

/// Milliseconds between two 32-bit tick counts, which wrap every 49.7 days.
fn idle_since(now: u32, last_input: u32) -> Duration {
    Duration::from_millis(u64::from(now.wrapping_sub(last_input)))
}

/// Time since Windows started, from `QueryPerformanceCounter`. Microsoft documents that it counts
/// "including the time when the machine was in a sleep state such as standby, hibernate, or connected
/// standby", which is what a session lease needs (ADR 0007). Never `QueryUnbiasedInterruptTime`,
/// which leaves sleep out.
///
/// # Errors
/// If Windows can't say.
pub fn performance_counter() -> io::Result<Duration> {
    let mut frequency = 0i64;
    let mut count = 0i64;
    // SAFETY: both pointers are to valid, writable i64s, as the APIs require; they write one value.
    unsafe {
        QueryPerformanceFrequency(&raw mut frequency).map_err(io::Error::other)?;
        QueryPerformanceCounter(&raw mut count).map_err(io::Error::other)?;
    }
    ticks(count, frequency).ok_or_else(|| io::Error::other("the performance counter frequency is zero"))
}

/// `count` ticks at `frequency` ticks a second, without overflow for any 64-bit count.
fn ticks(count: i64, frequency: i64) -> Option<Duration> {
    let count = u64::try_from(count).ok()?;
    let frequency = u64::try_from(frequency).ok().filter(|frequency| *frequency > 0)?;
    let nanos = u128::from(count % frequency) * 1_000_000_000 / u128::from(frequency);
    Some(Duration::new(count / frequency, u32::try_from(nanos).ok()?))
}

/// The Windows build number, for example 26100.
///
/// # Errors
/// If the registry value can't be read or isn't a number.
pub fn windows_build() -> io::Result<u32> {
    machine_string(r"SOFTWARE\Microsoft\Windows NT\CurrentVersion", "CurrentBuildNumber")?
        .trim()
        .parse()
        .map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "CurrentBuildNumber isn't a number"))
}

/// Which Windows this is: its build, its revision (`UBR`, which every update raises), its edition (`Core` is Home), and whether
/// it is a client Windows rather than a server.
///
/// # Errors
/// If a registry value can't be read.
pub fn windows_version() -> io::Result<(u32, u32, String, bool)> {
    const VERSION: &str = r"SOFTWARE\Microsoft\Windows NT\CurrentVersion";
    let revision = machine_dword(VERSION, "UBR")?;
    let edition = machine_string(VERSION, "EditionID")?;
    let client = machine_string(VERSION, "InstallationType")? == "Client";
    Ok((windows_build()?, revision, edition, client))
}

/// Who made this computer, as its firmware says (for example `ASUSTeK COMPUTER INC.`): the setup app picks the
/// "Show me how" page for turning virtualization on by it.
///
/// # Errors
/// If the registry value can't be read.
pub fn system_manufacturer() -> io::Result<String> {
    machine_string(r"HARDWARE\DESCRIPTION\System\BIOS", "SystemManufacturer").map(|text| text.trim().to_owned())
}

/// The processor's name as it gives it, for example `13th Gen Intel(R) Core(TM) i7-13700HX`.
///
/// # Errors
/// If the registry value can't be read.
pub fn processor_name() -> io::Result<String> {
    machine_string(r"HARDWARE\DESCRIPTION\System\CentralProcessor\0", "ProcessorNameString")
        .map(|text| text.split_whitespace().collect::<Vec<_>>().join(" "))
}

/// How many cores the processor has, not threads.
///
/// # Errors
/// If Windows can't say.
pub fn processor_cores() -> io::Result<u32> {
    let mut bytes = 0u32;
    // SAFETY: with no buffer the call only writes the size it needs to `bytes`, a valid, writable u32; it fails as documented.
    let _ = unsafe { GetLogicalProcessorInformation(None, &raw mut bytes) };
    let each = size_of::<SYSTEM_LOGICAL_PROCESSOR_INFORMATION>();
    let mut found = vec![SYSTEM_LOGICAL_PROCESSOR_INFORMATION::default(); (bytes as usize).div_ceil(each)];
    if found.is_empty() {
        return Err(io::Error::last_os_error());
    }
    // SAFETY: `found` is a writable buffer of at least `bytes` bytes, aligned for the entries the call writes, and `bytes` says so.
    unsafe { GetLogicalProcessorInformation(Some(found.as_mut_ptr()), &raw mut bytes) }.map_err(io::Error::other)?;
    let cores = found[..(bytes as usize / each).min(found.len())]
        .iter()
        .filter(|entry| entry.Relationship == RelationProcessorCore)
        .count();
    u32::try_from(cores).map_err(io::Error::other)
}

/// The laptop's memory, in MB.
///
/// # Errors
/// If Windows can't say.
pub fn total_memory_mb() -> io::Result<u64> {
    let mut status =
        MEMORYSTATUSEX { dwLength: u32::try_from(size_of::<MEMORYSTATUSEX>()).unwrap_or(64), ..Default::default() };
    // SAFETY: `status` is a valid, writable MEMORYSTATUSEX with dwLength set, as the API requires.
    unsafe { GlobalMemoryStatusEx(&raw mut status) }.map_err(io::Error::from)?;
    Ok(status.ullTotalPhys / (1024 * 1024))
}

/// Whether this PC's processor is ARM, which the setup app doesn't support yet: the machine's own `PROCESSOR_ARCHITECTURE`
/// (`ARM64`, `AMD64` or `x86`), which is what it is even for a program running under emulation.
#[must_use]
pub fn is_arm() -> bool {
    machine_string(r"SYSTEM\CurrentControlSet\Control\Session Manager\Environment", "PROCESSOR_ARCHITECTURE")
        .is_ok_and(|architecture| architecture.trim().to_ascii_uppercase().starts_with("ARM"))
}

/// Whether Windows runs in S mode, which only lets Microsoft Store apps run: its code-integrity policy asks for it.
#[must_use]
pub fn is_s_mode() -> bool {
    machine_dword(r"SYSTEM\CurrentControlSet\Control\CI\Policy", "SkuPolicyRequired").is_ok_and(|value| value == 1)
}

/// A number under `HKEY_LOCAL_MACHINE`, read only.
fn machine_dword(key: &str, value: &str) -> io::Result<u32> {
    let key = wide(key);
    let value = wide(value);
    let mut data = 0u32;
    let mut size = u32::try_from(size_of::<u32>()).unwrap_or(4);
    // SAFETY: the key and value names are NUL-terminated UTF-16; `data` is a writable u32 and `size` its size in bytes.
    let status = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            PCWSTR(key.as_ptr()),
            PCWSTR(value.as_ptr()),
            RRF_RT_REG_DWORD,
            None,
            Some((&raw mut data).cast::<c_void>()),
            Some(&raw mut size),
        )
    };
    if status != ERROR_SUCCESS {
        return Err(io::Error::from_raw_os_error(i32::try_from(status.0).unwrap_or(i32::MAX)));
    }
    Ok(data)
}

/// Whether a key is there under `HKEY_LOCAL_MACHINE`; one that can't be opened counts as not there.
fn machine_key_exists(key: &str) -> bool {
    let key = wide(key);
    let mut opened = HKEY::default();
    // SAFETY: the key's name is NUL-terminated UTF-16, and `opened` is a writable handle the call fills.
    let status =
        unsafe { RegOpenKeyExW(HKEY_LOCAL_MACHINE, PCWSTR(key.as_ptr()), None, KEY_QUERY_VALUE, &raw mut opened) };
    if status != ERROR_SUCCESS {
        return false;
    }
    // SAFETY: the handle came from RegOpenKeyExW and is closed exactly once.
    unsafe {
        let _ = RegCloseKey(opened);
    }
    true
}

/// Whether Windows has installed an update and waits for a restart to finish it.
#[must_use]
pub fn restart_pending() -> bool {
    machine_key_exists(r"SOFTWARE\Microsoft\Windows\CurrentVersion\WindowsUpdate\Auto Update\RebootRequired")
        || machine_key_exists(r"SOFTWARE\Microsoft\Windows\CurrentVersion\Component Based Servicing\RebootPending")
}

/// The owner's active hours, from and until, local time: Windows doesn't restart for an update by itself in them.
///
/// # Errors
/// If a registry value can't be read.
pub fn active_hours() -> io::Result<(u8, u8)> {
    const SETTINGS: &str = r"SOFTWARE\Microsoft\WindowsUpdate\UX\Settings";
    let hour = |name| machine_dword(SETTINGS, name).map(|hour| u8::try_from(hour % 24).unwrap_or(0));
    Ok((hour("ActiveHoursStart")?, hour("ActiveHoursEnd")?))
}

/// A text value under `HKEY_LOCAL_MACHINE`, read only.
fn machine_string(key: &str, value: &str) -> io::Result<String> {
    let key = wide(key);
    let value = wide(value);
    let mut buffer = [0u16; 256];
    let mut size = u32::try_from(size_of_val(&buffer)).unwrap_or(512);
    // SAFETY: the key and value names are NUL-terminated UTF-16; `buffer` is writable for `size`
    // bytes, and RegGetValueW writes at most that many (NUL-terminated for RRF_RT_REG_SZ).
    let status = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            PCWSTR(key.as_ptr()),
            PCWSTR(value.as_ptr()),
            RRF_RT_REG_SZ,
            None,
            Some(buffer.as_mut_ptr().cast::<c_void>()),
            Some(&raw mut size),
        )
    };
    if status != ERROR_SUCCESS {
        return Err(io::Error::from_raw_os_error(i32::try_from(status.0).unwrap_or(i32::MAX)));
    }
    let length = buffer.iter().position(|c| *c == 0).unwrap_or(buffer.len());
    Ok(String::from_utf16_lossy(&buffer[..length]))
}

/// A security descriptor from SDDL, freed with `LocalFree` when dropped.
pub(crate) struct SecurityDescriptor(pub(crate) PSECURITY_DESCRIPTOR);

impl SecurityDescriptor {
    pub(crate) fn from_sddl(sddl: &str) -> io::Result<Self> {
        let sddl = wide(sddl);
        let mut descriptor = PSECURITY_DESCRIPTOR::default();
        // SAFETY: `sddl` is NUL-terminated UTF-16 and `descriptor` is a valid out-pointer; on
        // success Windows allocates the descriptor with LocalAlloc, freed in Drop.
        unsafe {
            ConvertStringSecurityDescriptorToSecurityDescriptorW(
                PCWSTR(sddl.as_ptr()),
                SDDL_REVISION_1,
                &raw mut descriptor,
                None,
            )
        }
        .map_err(io::Error::from)?;
        Ok(Self(descriptor))
    }
}

impl Drop for SecurityDescriptor {
    fn drop(&mut self) {
        // SAFETY: the pointer came from a LocalAlloc in Windows and is freed exactly once.
        unsafe {
            LocalFree(Some(HLOCAL(self.0.0)));
        }
    }
}

/// Creates a new file that only SYSTEM and the signed-in owner can open, for writing. The access list is part of the
/// creation, so no other account ever has a moment to open the file.
///
/// # Errors
/// If the file exists or can't be created.
pub fn create_private_file(path: &Path) -> io::Result<File> {
    let descriptor = SecurityDescriptor::from_sddl(&crate::private_file_sddl(&crate::current_user_sid()?))?;
    let attributes = SECURITY_ATTRIBUTES {
        nLength: u32::try_from(size_of::<SECURITY_ATTRIBUTES>()).unwrap_or(24),
        lpSecurityDescriptor: descriptor.0.0,
        bInheritHandle: false.into(),
    };
    let name = wide(path.as_os_str());
    // SAFETY: `name` is NUL-terminated UTF-16 and `attributes` points to a valid descriptor that
    // outlives the call.
    let handle = unsafe {
        CreateFileW(
            PCWSTR(name.as_ptr()),
            FILE_GENERIC_WRITE.0,
            FILE_SHARE_NONE,
            Some(&raw const attributes),
            CREATE_NEW,
            FILE_ATTRIBUTE_NORMAL,
            None,
        )
    }
    .map_err(io::Error::from)?;
    // SAFETY: CreateFileW returned a new, valid handle that nothing else owns; File takes
    // ownership and closes it.
    Ok(unsafe { File::from_raw_handle(handle.0 as RawHandle) })
}

/// A SID as text, for example `S-1-5-21-…-1001`: always the number, never an SDDL alias.
///
/// # Errors
/// If Windows can't convert it.
pub(crate) fn sid_text(sid: PSID) -> io::Result<String> {
    let mut text = PWSTR::null();
    // SAFETY: the caller passes a valid SID; Windows allocates `text` with LocalAlloc.
    unsafe { ConvertSidToStringSidW(sid, &raw mut text) }.map_err(io::Error::other)?;
    // SAFETY: on success `text` is a NUL-terminated UTF-16 string.
    let result = unsafe { text.to_string() };
    // SAFETY: `text` came from a LocalAlloc in Windows and is freed exactly once.
    unsafe {
        LocalFree(Some(HLOCAL(text.0.cast())));
    }
    result.map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "the SID isn't valid UTF-16"))
}

/// A file's access list as accounts and rights, read entry by entry, so it compares the same whatever alias Windows
/// would print for an account.
///
/// # Errors
/// If the file's security can't be read, it has no access list (anyone may open it), or an entry is of a kind other
/// than allow or deny.
pub fn file_access(path: &Path) -> io::Result<crate::FileAccess> {
    const ALLOWED: u8 = 0; // ACCESS_ALLOWED_ACE_TYPE
    const DENIED: u8 = 1; // ACCESS_DENIED_ACE_TYPE
    let name = wide(path.as_os_str());
    let mut descriptor = PSECURITY_DESCRIPTOR::default();
    let mut dacl: *mut ACL = std::ptr::null_mut();
    // SAFETY: `name` is NUL-terminated UTF-16 and both out-pointers are valid; Windows allocates the descriptor with
    // LocalAlloc, freed by the wrapper below, and `dacl` points inside it.
    let status = unsafe {
        GetNamedSecurityInfoW(
            PCWSTR(name.as_ptr()),
            SE_FILE_OBJECT,
            DACL_SECURITY_INFORMATION,
            None,
            None,
            Some(&raw mut dacl),
            None,
            &raw mut descriptor,
        )
    };
    if status != ERROR_SUCCESS {
        return Err(io::Error::from_raw_os_error(i32::try_from(status.0).unwrap_or(i32::MAX)));
    }
    let descriptor = SecurityDescriptor(descriptor);
    let mut control = 0u16;
    let mut revision = 0u32;
    // SAFETY: `descriptor` is valid and both out-pointers are writable.
    unsafe { GetSecurityDescriptorControl(descriptor.0, &raw mut control, &raw mut revision) }
        .map_err(io::Error::from)?;
    if dacl.is_null() {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "the file has no access list: anyone may open it"));
    }
    // SAFETY: `dacl` is non-null and points into `descriptor`, alive until the end of this function.
    let count = unsafe { (*dacl).AceCount };
    let mut entries = Vec::with_capacity(usize::from(count));
    for index in 0..u32::from(count) {
        let mut ace: *mut c_void = std::ptr::null_mut();
        // SAFETY: `dacl` is valid and `index` is below its count; `ace` is a valid out-pointer.
        unsafe { GetAce(dacl, index, &raw mut ace) }.map_err(io::Error::from)?;
        // SAFETY: GetAce points `ace` at an entry inside the access list, and every entry starts with an ACE_HEADER.
        let header = unsafe { std::ptr::read_unaligned(ace.cast::<ACE_HEADER>()) };
        let allowed = match header.AceType {
            ALLOWED => true,
            DENIED => false,
            other => {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    format!("an access entry of type {other}, neither allow nor deny"),
                ));
            }
        };
        // Allow and deny entries share ACCESS_ALLOWED_ACE's layout: the header, the rights, then the SID from SidStart.
        let entry = ace.cast::<ACCESS_ALLOWED_ACE>();
        // SAFETY: the header said this is an allow or deny entry, so the rights follow it.
        let rights = unsafe { std::ptr::read_unaligned(&raw const (*entry).Mask) };
        // SAFETY: as above; the SID starts at SidStart and lies within the entry.
        let sid = PSID(unsafe { (&raw mut (*entry).SidStart).cast::<c_void>() });
        entries.push(crate::AccessEntry {
            account: sid_text(sid)?,
            rights,
            allowed,
            inherited: u32::from(header.AceFlags) & INHERITED_ACE.0 != 0,
        });
    }
    Ok(crate::FileAccess { protected: control & SE_DACL_PROTECTED.0 != 0, entries })
}

#[cfg(test)]
mod tests {
    use std::io::Write;

    use super::*;

    #[test]
    fn idle_time_handles_the_tick_count_wrapping() {
        assert_eq!(idle_since(5_000, 2_000), Duration::from_secs(3));
        assert_eq!(idle_since(1_000, u32::MAX - 999), Duration::from_secs(2));
    }

    #[test]
    fn ticks_convert_exactly() {
        assert_eq!(ticks(30_000_000, 10_000_000), Some(Duration::from_secs(3)));
        assert_eq!(ticks(15_000_001, 10_000_000), Some(Duration::new(1, 500_000_100)));
        assert_eq!(ticks(i64::MAX, 10_000_000).map(|d| d.as_secs()), Some(922_337_203_685));
        assert_eq!(ticks(1, 0), None);
        assert_eq!(ticks(-1, 10_000_000), None);
    }

    #[test]
    fn the_performance_counter_moves_forward() {
        let first = performance_counter().unwrap();
        std::thread::sleep(Duration::from_millis(20));
        assert!(performance_counter().unwrap() >= first + Duration::from_millis(15));
    }

    #[test]
    fn idle_time_reads() {
        idle_time().unwrap();
    }

    #[test]
    fn the_build_number_and_the_maker_read() {
        assert!(windows_build().unwrap() >= 10_000);
        let (build, revision, edition, _) = windows_version().unwrap();
        assert!(build == windows_build().unwrap() && revision > 0 && !edition.is_empty());
        system_manufacturer().unwrap();
    }

    #[test]
    fn a_private_file_allows_only_system_and_its_owner() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("host.key");
        let mut file = create_private_file(&path).unwrap();
        file.write_all(b"secret").unwrap();
        drop(file);

        let access = file_access(&path).unwrap();
        assert_eq!(access, crate::private_file_access(&crate::current_user_sid().unwrap()));
        assert!(create_private_file(&path).is_err(), "an existing file is never replaced");
    }
}
