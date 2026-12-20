//! The oldest WSL kernel a laptop may host on (ADR 0081), read from `agent/distro/wsl-kernel.json`, where each reason has its
//! source. One list for the setup app, which asks `wsl --version` before it installs anything, and the runner's self-test,
//! which asks the kernel it's running on.

use std::sync::OnceLock;

use serde::Deserialize;

const LIST: &str = include_str!("../../distro/wsl-kernel.json");
/// What every kernel of Microsoft's for WSL 2 has in its name.
const WSL_MARK: &str = "microsoft";

#[derive(Deserialize)]
struct List {
    fixes: Vec<Fix>,
}

#[derive(Deserialize)]
struct Fix {
    cve: String,
    kernel: String,
    required: bool,
}

/// How a kernel stands against the minimum.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Standing {
    /// At the minimum or newer.
    Current,
    /// Older than the minimum, which this names.
    TooOld(String),
    /// Not one of Microsoft's kernels for WSL, or not a version: nothing is known about its fixes.
    Unknown,
}

type Version = [u32; 4];

/// `6.18.54.1-microsoft-standard-WSL2` and `6.18.54.1-1` alike.
fn parse(release: &str) -> Option<Version> {
    let mut parts = release.trim().split(['-', '+', ' ']).next()?.split('.').map(|part| part.parse::<u32>().ok());
    let version = [parts.next()??, parts.next()??, parts.next()??, parts.next().flatten().unwrap_or(0)];
    parts.next().is_none().then_some(version)
}

fn newest() -> &'static (Version, Fix) {
    static NEWEST: OnceLock<(Version, Fix)> = OnceLock::new();
    NEWEST.get_or_init(|| {
        let list: List = serde_json::from_str(LIST).expect("agent/distro/wsl-kernel.json is this build's own file");
        list.fixes
            .into_iter()
            .filter(|fix| fix.required)
            .map(|fix| (parse(&fix.kernel).expect("each entry's kernel is a version"), fix))
            .max_by_key(|(version, _)| *version)
            .expect("the list names at least one required fix")
    })
}

/// The minimum, for example `6.18.54.1`.
#[must_use]
pub fn minimum() -> &'static str {
    &newest().1.kernel
}

/// The hole the minimum closes, for example `CVE-2026-80521`.
#[must_use]
pub fn closes() -> &'static str {
    &newest().1.cve
}

/// How the kernel WSL would run stands, from its version alone (the `Kernel version:` line of `wsl --version`).
#[must_use]
pub fn installed(version: &str) -> Standing {
    match parse(version) {
        None => Standing::Unknown,
        Some(version) if version >= newest().0 => Standing::Current,
        Some(_) => Standing::TooOld(minimum().to_owned()),
    }
}

/// How the kernel running now stands, from its full release (`uname -r`): one that isn't Microsoft's is [`Standing::Unknown`]
/// whatever its number, since a number says nothing about another maker's fixes.
#[must_use]
pub fn running(release: &str) -> Standing {
    if release.contains(WSL_MARK) { installed(release) } else { Standing::Unknown }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_wsl_kernel_below_the_newest_required_fix_is_too_old_and_another_makers_is_unknown() {
        assert_eq!(minimum(), "6.18.54.1");
        assert_eq!(running("6.18.54.1-microsoft-standard-WSL2"), Standing::Current);
        assert_eq!(running("6.18.58.1-microsoft-standard-WSL2"), Standing::Current);
        assert_eq!(installed("6.18.64.2-1"), Standing::Current);
        for old in [
            "6.18.40.1-microsoft-standard-WSL2",
            "6.6.123.2-microsoft-standard-WSL2",
            "5.15.167.4-microsoft-standard-WSL2",
        ] {
            assert_eq!(running(old), Standing::TooOld("6.18.54.1".to_owned()), "{old}");
        }
        assert_eq!(running("7.0.14-linuxkit"), Standing::Unknown);
        assert_eq!(installed("unknown"), Standing::Unknown);
    }
}
