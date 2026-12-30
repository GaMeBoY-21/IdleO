//! The host agent's only `unsafe` code: the Windows API calls that have no safe wrapper. Every `unsafe` block is in a
//! module below and says why it is sound. On other systems only the pure helpers ([`private_file_sddl`],
//! [`pipe_sddl`]) exist.
//!
//! - `windows`: time since the last keyboard or mouse input (`GetLastInputInfo`), the Windows build, free disk space,
//!   the lease clock (`QueryPerformanceCounter`), and creating a file whose access list allows only SYSTEM and the
//!   signed-in owner, applied atomically at creation, for `host.key`.
//! - `session`: the owner's SID, whether a game or full-screen app is open (`SHQueryUserNotificationState`), the power
//!   line (`GetSystemPowerStatus`), whether firmware virtualization is on, and keeping Windows awake (`PowerSetRequest`).
//! - `network`: whether the internet connection is metered (the `WinRT` `NetworkInformation` API, which needs no `unsafe`).
//! - `toast`: Windows toasts (the `WinRT` `ToastNotification` API, which needs no `unsafe` either).
//! - `ending`: hearing that Windows is about to restart, shut down or sleep, through a window that's never shown.
//! - [`registry`]: `HKEY_CURRENT_USER` only: the Run, RunOnce and Uninstall entries.
//! - `signature`: who signed a program (`WinVerifyTrust`).
//! - `shell`: the Start-menu shortcut, a message box, the uninstaller's task dialogs, and the local channel's named pipe
//!   whose access list allows only the owner and SYSTEM.
#![deny(unsafe_code)]

#[cfg(windows)]
#[allow(unsafe_code)] // See the crate docs.
mod ending;

#[cfg(windows)]
#[allow(unsafe_code)] // One of the few places unsafe is allowed in the agent; see the crate docs.
mod windows;

#[cfg(windows)]
#[allow(unsafe_code)] // See the crate docs.
mod session;

#[cfg(windows)]
mod network;

#[cfg(windows)]
#[allow(unsafe_code)] // See the crate docs.
pub mod registry;

#[cfg(windows)]
#[allow(unsafe_code)] // See the crate docs.
mod signature;

#[cfg(windows)]
mod toast;

#[cfg(windows)]
#[allow(unsafe_code)] // See the crate docs.
mod shell;

/// What Windows said is about to happen.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Ending {
    /// Restart, shut down or sign out.
    Session,
    /// Sleep or hibernation.
    Sleep,
}

#[cfg(windows)]
pub use crate::ending::watch_for_ending;
#[cfg(windows)]
pub use crate::network::connection_is_metered;
#[cfg(windows)]
pub use crate::session::{
    KeepAwake, ac_line_status, current_user_sid, user_notification_state, virtualization_enabled,
};
#[cfg(windows)]
pub use crate::shell::{Progress, ask, create_pipe_server, create_shortcut, message_box, progress};
#[cfg(windows)]
pub use crate::signature::{Signature, signature};
#[cfg(windows)]
pub use crate::toast::toast;
#[cfg(windows)]
pub use crate::windows::{
    active_hours, create_private_file, disk_size, file_access, free_disk_space, idle_time, is_arm, is_s_mode,
    performance_counter, processor_cores, processor_name, restart_pending, system_manufacturer, total_memory_mb,
    windows_build, windows_version,
};

/// The language and country this Windows account writes in, as Windows names it: `en-IN`, `de-DE`. English when it doesn't say.
#[cfg(windows)]
#[must_use]
pub fn locale() -> String {
    registry::get_string(r"Control Panel\International", "LocaleName").ok().flatten().unwrap_or_else(|| "en".to_owned())
}

/// `text` made safe to put inside an XML element or attribute (a toast's words come from the agent's status, which carries
/// nothing a person typed, but the XML is built here and must never be breakable).
#[must_use]
pub fn xml_escape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            c if c.is_control() && c != '\n' => {}
            c => out.push(c),
        }
    }
    out
}

/// A toast's XML: two lines of text, and `launch` as the address a click opens (by protocol activation).
#[must_use]
pub fn toast_xml(title: &str, text: &str, launch: &str) -> String {
    format!(
        "<toast activationType=\"protocol\" launch=\"{}\"><visual><binding template=\"ToastGeneric\"><text>{}</text><text>{}</text></binding></visual></toast>",
        xml_escape(launch),
        xml_escape(title),
        xml_escape(text)
    )
}

/// The access list `host.key` gets: protected from inheritance, full access for SYSTEM (`SY`) and the signed-in owner
/// whose agent made it, nobody else; not even Administrators, so the agent never needs to run elevated (ADR 0033).
#[must_use]
pub fn private_file_sddl(owner_sid: &str) -> String {
    format!("D:P(A;;FA;;;SY)(A;;FA;;;{owner_sid})")
}

/// SYSTEM's SID, the account `SY` names in SDDL.
pub const SYSTEM_SID: &str = "S-1-5-18";

/// Full access to a file (`FILE_ALL_ACCESS`, what `FA` names in SDDL).
pub const FILE_ALL_ACCESS: u32 = 0x001F_01FF;

/// One entry of a file's access list as Windows holds it: the account by its SID (never an alias such as `LA`, which
/// Windows writes for a machine's built-in Administrator), the rights given or denied, and whether it was inherited.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AccessEntry {
    pub account: String,
    pub rights: u32,
    pub allowed: bool,
    pub inherited: bool,
}

/// A file's access list: whether it is protected from its folder's, and its entries in order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FileAccess {
    pub protected: bool,
    pub entries: Vec<AccessEntry>,
}

/// What [`private_file_sddl`] gives a file, as accounts and rights: protected, and full access for SYSTEM and the owner
/// alone.
#[must_use]
pub fn private_file_access(owner_sid: &str) -> FileAccess {
    let full = |account: &str| AccessEntry {
        account: account.to_owned(),
        rights: FILE_ALL_ACCESS,
        allowed: true,
        inherited: false,
    };
    FileAccess { protected: true, entries: vec![full(SYSTEM_SID), full(owner_sid)] }
}

/// The access list of the local channel's named pipe: SYSTEM and the signed-in owner, nobody else (ADR 0033).
#[must_use]
pub fn pipe_sddl(owner_sid: &str) -> String {
    format!("D:P(A;;GA;;;SY)(A;;GA;;;{owner_sid})")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_access_lists_name_only_system_and_the_owner() {
        assert_eq!(private_file_sddl("S-1-5-21-1-2-3-1001"), "D:P(A;;FA;;;SY)(A;;FA;;;S-1-5-21-1-2-3-1001)");
        assert_eq!(pipe_sddl("S-1-5-21-1-2-3-1001"), "D:P(A;;GA;;;SY)(A;;GA;;;S-1-5-21-1-2-3-1001)");
        assert!(!private_file_sddl("S-1-5-21-1").contains(";BA)"));
        let access = private_file_access("S-1-5-21-1-2-3-1001");
        assert!(access.protected);
        let accounts: Vec<_> = access.entries.iter().map(|entry| entry.account.as_str()).collect();
        assert_eq!(accounts, ["S-1-5-18", "S-1-5-21-1-2-3-1001"]);
        assert!(
            access.entries.iter().all(|entry| entry.allowed && entry.rights == FILE_ALL_ACCESS && !entry.inherited)
        );
    }

    #[test]
    fn what_goes_in_a_toasts_xml_cannot_break_out_of_it() {
        assert_eq!(
            xml_escape(r#"<b>"Tom" & 'Jerry'</b>"#),
            "&lt;b&gt;&quot;Tom&quot; &amp; &apos;Jerry&apos;&lt;/b&gt;"
        );
        assert_eq!(xml_escape("a\u{0}b"), "ab");
        let xml = toast_xml("Payout sent", "₹999.00 is on its way", "idleo:open/earnings");
        assert!(xml.contains("launch=\"idleo:open/earnings\"") && xml.contains("<text>₹999.00 is on its way</text>"));
        assert!(!toast_xml("\"><evil/>", "x", "y").contains("<evil/>"));
    }
}
