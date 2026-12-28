//! The oldest Windows and NVIDIA drivers a laptop may host on (ADR 0092): one list, `agent/distro/host-minimums.json`, and the
//! one rule that reads it, for setup, the self-test and the running agent.
//!
//! A job holds `/dev/dxg`, which leads to Windows' graphics kernel and NVIDIA's driver, so a known hole there is a way past the
//! container and WSL alike. Two traps the rule avoids:
//!
//! - **Builds are compared whole, within their release.** 26200.9000 is a higher number than 26100.10248 and has fewer fixes.
//!   Windows Server shares build 26100 with revisions of its own, so it has no minimum here and can't host.
//! - **Drivers are compared within their branch.** NVIDIA keeps several alive: 610.60 is a higher number than 596.86 and lacks two
//!   of its fixes. A branch the list doesn't name proves nothing.
//!
//! A newer list travels signed, the way the blocklist does (ADR 0041), so a minimum can be raised without a release of the app.
//! It can only raise: [`Minimums::raised_by`] never goes under what the app was built with.

use std::fmt;
use std::sync::LazyLock;

use serde::Deserialize;
use time::Date;
use time::macros::format_description;

use crate::blocklist::{self, BlocklistError};

/// The list this app was built with.
const BUILT_IN: &str = include_str!("../../distro/host-minimums.json");

static BUILT_IN_LIST: LazyLock<Minimums> = LazyLock::new(|| {
    Minimums::parse(BUILT_IN.as_bytes()).expect("agent/distro/host-minimums.json is this build's own file")
});

/// The Windows a laptop runs, as its registry says.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WindowsVersion {
    /// `CurrentBuildNumber`, for example 26200.
    pub build: u32,
    /// `UBR`, the part after the dot, which every update raises.
    pub revision: u32,
    /// `EditionID`, for example `Core` (Home), `Professional` or `Enterprise`.
    pub edition: String,
    /// `InstallationType` is `Client`: not Windows Server.
    pub client: bool,
}

impl fmt::Display for WindowsVersion {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}.{}", self.build, self.revision)
    }
}

/// How a laptop's Windows or driver stands.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Standing {
    /// At its minimum or newer.
    Current,
    /// Older than this, the least one with the fixes.
    TooOld(String),
    /// No minimum is known for it, or its vendor sends it no more security updates: updating within it doesn't help.
    Unsupported,
}

impl Standing {
    /// Whether a laptop may host on it.
    #[must_use]
    pub fn is_current(&self) -> bool {
        *self == Self::Current
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Release {
    build: u32,
    revision: u32,
    home: Date,
    business: Date,
}

/// A driver's version, major then minor.
type Driver = (u32, u32);

#[derive(Debug, Clone, PartialEq, Eq)]
struct Branch {
    name: String,
    from: Driver,
    below: Driver,
    geforce: Option<Driver>,
    workstation: Option<Driver>,
}

/// The minimums in force.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Minimums {
    version: String,
    windows: Vec<Release>,
    drivers: Vec<Branch>,
}

#[derive(Deserialize)]
struct File {
    version: String,
    windows: Vec<WindowsEntry>,
    drivers: Vec<DriverEntry>,
}

#[derive(Deserialize)]
struct WindowsEntry {
    build: u32,
    revision: u32,
    home: String,
    business: String,
    sources: Vec<String>,
}

#[derive(Deserialize)]
struct DriverEntry {
    branch: String,
    from: String,
    below: String,
    geforce: Option<String>,
    workstation: Option<String>,
    sources: Vec<String>,
}

impl Minimums {
    /// The list this app was built with.
    #[must_use]
    pub fn built_in() -> &'static Self {
        &BUILT_IN_LIST
    }

    /// Reads a list.
    ///
    /// # Errors
    /// If it isn't one: every entry needs a source, and a date or version that doesn't parse is a mistake, never skipped.
    pub fn parse(bytes: &[u8]) -> Result<Self, String> {
        let version = blocklist::version_of(bytes).map_err(|e| e.to_string())?;
        let file: File = serde_json::from_slice(bytes).map_err(|e| format!("not a list of minimums: {e}"))?;
        debug_assert_eq!(version, file.version);
        let sourced = |sources: &[String], what: &str| {
            if !sources.is_empty() && sources.iter().all(|source| source.starts_with("https://")) {
                Ok(())
            } else {
                Err(format!("{what} names no advisory"))
            }
        };
        let windows = file
            .windows
            .into_iter()
            .map(|entry| {
                sourced(&entry.sources, &format!("Windows build {}", entry.build))?;
                Ok(Release {
                    build: entry.build,
                    revision: entry.revision,
                    home: date(&entry.home)?,
                    business: date(&entry.business)?,
                })
            })
            .collect::<Result<Vec<_>, String>>()?;
        let drivers = file
            .drivers
            .into_iter()
            .map(|entry| {
                sourced(&entry.sources, &entry.branch)?;
                let branch = Branch {
                    from: driver(&entry.from)?,
                    below: driver(&entry.below)?,
                    geforce: entry.geforce.as_deref().map(driver).transpose()?,
                    workstation: entry.workstation.as_deref().map(driver).transpose()?,
                    name: entry.branch,
                };
                let inside = |least: Option<Driver>| least.is_none_or(|v| v >= branch.from && v < branch.below);
                if inside(branch.geforce) && inside(branch.workstation) {
                    Ok(branch)
                } else {
                    Err(format!("{}'s minimum isn't one of its own versions", branch.name))
                }
            })
            .collect::<Result<Vec<_>, String>>()?;
        Ok(Self { version, windows, drivers })
    }

    /// Verifies `signature` over `bytes` with the key baked into this build, and reads the list.
    ///
    /// # Errors
    /// See [`BlocklistError`], which names what every signed list shares.
    pub fn verify_with_baked_key(bytes: &[u8], signature: &[u8]) -> Result<Self, BlocklistError> {
        let key = crate::keys::RELEASE_KEY.ok_or(BlocklistError::NoKey)?;
        Self::verify(bytes, signature, &key)
    }

    /// Verifies `signature` over `bytes` with the raw Ed25519 public key `key`, and reads the list.
    ///
    /// # Errors
    /// See [`BlocklistError`].
    pub fn verify(bytes: &[u8], signature: &[u8], key: &[u8; 32]) -> Result<Self, BlocklistError> {
        blocklist::verify_signed(bytes, signature, key)?;
        Self::parse(bytes).map_err(BlocklistError::Invalid)
    }

    /// When the list was issued.
    #[must_use]
    pub fn version(&self) -> &str {
        &self.version
    }

    /// These minimums with a newer list's over them. What the newer one names decides, except that no minimum goes under this
    /// one's, and an older list changes nothing.
    #[must_use]
    pub fn raised_by(&self, newer: &Self) -> Self {
        if !blocklist::is_newer(&newer.version, &self.version) {
            return self.clone();
        }
        let windows = newer
            .windows
            .iter()
            .map(|release| {
                let own = self.windows.iter().find(|own| own.build == release.build);
                Release { revision: own.map_or(0, |own| own.revision).max(release.revision), ..release.clone() }
            })
            .collect();
        let drivers = newer
            .drivers
            .iter()
            .map(|branch| {
                let own = self.drivers.iter().find(|own| own.name == branch.name);
                let least =
                    |newer: Option<Driver>, own: Option<Driver>| newer.map(|newer| newer.max(own.unwrap_or((0, 0))));
                Branch {
                    geforce: least(branch.geforce, own.and_then(|own| own.geforce)),
                    workstation: least(branch.workstation, own.and_then(|own| own.workstation)),
                    ..branch.clone()
                }
            })
            .collect();
        Self { version: newer.version.clone(), windows, drivers }
    }

    /// A Windows that is at its minimum, the one supported longest: what an invented laptop runs (tests, setup's demo).
    ///
    /// # Panics
    /// If the list names no Windows at all, which the app's own never does.
    #[must_use]
    pub fn a_current_windows(&self) -> WindowsVersion {
        let release = self.windows.iter().max_by_key(|release| release.home).expect("the list names a Windows");
        WindowsVersion { build: release.build, revision: release.revision, edition: "Core".to_owned(), client: true }
    }

    /// A driver that is at its minimum for every card, the newest: an invented laptop's.
    ///
    /// # Panics
    /// If no branch has one, which the app's own list always does.
    #[must_use]
    pub fn a_current_driver(&self) -> String {
        let least = self.drivers.iter().filter_map(|branch| branch.geforce.zip(branch.workstation));
        let (major, minor) = least.map(|(geforce, other)| geforce.max(other)).max().expect("the list names a driver");
        format!("{major}.{minor:02}")
    }

    /// How a laptop's Windows stands on `today`.
    #[must_use]
    pub fn windows(&self, version: &WindowsVersion, today: Date) -> Standing {
        let release = self.windows.iter().find(|release| version.client && release.build == version.build);
        let Some(release) = release else { return Standing::Unsupported };
        let business = ["Enterprise", "Education", "IoTEnterprise", "ServerRdsh"];
        let last = if business.iter().any(|edition| version.edition.starts_with(edition)) {
            release.business
        } else {
            release.home
        };
        if today > last {
            Standing::Unsupported
        } else if version.revision >= release.revision {
            Standing::Current
        } else {
            Standing::TooOld(format!("{}.{}", release.build, release.revision))
        }
    }

    /// How an NVIDIA driver (`621.47`) stands for the card it drives, by the card's name.
    #[must_use]
    pub fn driver(&self, version: &str, card: &str) -> Standing {
        let Ok(found) = driver(version) else { return Standing::Unsupported };
        let least = self
            .drivers
            .iter()
            .find(|branch| found >= branch.from && found < branch.below)
            .and_then(|branch| if card.contains("GeForce") { branch.geforce } else { branch.workstation });
        match least {
            None => Standing::Unsupported,
            Some(least) if found >= least => Standing::Current,
            Some(least) => Standing::TooOld(format!("{}.{:02}", least.0, least.1)),
        }
    }
}

fn date(text: &str) -> Result<Date, String> {
    Date::parse(text, format_description!("[year]-[month]-[day]")).map_err(|_| format!("{text:?} isn't a date"))
}

/// NVIDIA writes two digits after the point; anything else isn't a version of theirs.
fn driver(text: &str) -> Result<Driver, String> {
    let (major, minor) = text.trim().split_once('.').ok_or_else(|| format!("{text:?} isn't a driver version"))?;
    match (major.parse(), minor.parse()) {
        (Ok(major), Ok(number)) if minor.len() == 2 => Ok((major, number)),
        _ => Err(format!("{text:?} isn't a driver version")),
    }
}

#[cfg(test)]
mod tests {
    use ed25519_dalek::{Signer, SigningKey};
    use time::macros::date;

    use super::*;

    const TODAY: Date = date!(2026 - 12 - 28);
    const GEFORCE: &str = "NVIDIA GeForce RTX 4060 Laptop GPU";
    const WORKSTATION: &str = "NVIDIA RTX A2000 Laptop GPU";

    fn windows(build: u32, revision: u32, edition: &str) -> WindowsVersion {
        WindowsVersion { build, revision, edition: edition.to_owned(), client: true }
    }

    fn standing(version: &WindowsVersion) -> Standing {
        Minimums::built_in().windows(version, TODAY)
    }

    #[test]
    fn a_windows_is_compared_with_its_own_release_whole() {
        assert_eq!(standing(&windows(26_200, 10_248, "Core")), Standing::Current);
        assert_eq!(standing(&windows(26_300, 10_253, "Professional")), Standing::Current);
        assert_eq!(standing(&windows(28_000, 3_779, "Core")), Standing::Current, "26H1 counts its own revisions");
        assert_eq!(standing(&windows(26_200, 10_075, "Core")), Standing::TooOld("26200.10248".to_owned()));
        assert_eq!(standing(&windows(26_300, 9_974, "Core")), Standing::TooOld("26300.10248".to_owned()));
        assert_eq!(standing(&windows(19_045, 6_456, "Core")), Standing::TooOld("19045.7940".to_owned()));
        assert_eq!(standing(&windows(19_045, 7_943, "Core")), Standing::Current, "only one that gets ESU has it");
    }

    #[test]
    fn a_windows_without_a_minimum_or_without_security_updates_cant_host() {
        for (build, revision) in [(22_631, 7_714), (22_621, 6_060), (26_220, 99_999), (30_000, 1), (19_044, 7_943)] {
            assert_eq!(standing(&windows(build, revision, "Core")), Standing::Unsupported, "{build}.{revision}");
        }
        assert_eq!(
            standing(&windows(26_100, 10_253, "Core")),
            Standing::Unsupported,
            "24H2 Home ended in October 2026"
        );
        assert_eq!(standing(&windows(26_100, 10_253, "Enterprise")), Standing::Current);
        let server = WindowsVersion { client: false, ..windows(26_100, 32_000, "ServerDatacenter") };
        assert_eq!(standing(&server), Standing::Unsupported, "a server's revisions are its own");
        let list = Minimums::built_in();
        assert_eq!(list.windows(&windows(26_200, 20_000, "Core"), date!(2027 - 10 - 12)), Standing::Current);
        assert_eq!(list.windows(&windows(26_200, 20_000, "Core"), date!(2027 - 10 - 13)), Standing::Unsupported);
    }

    #[test]
    fn a_driver_is_compared_within_its_branch_and_for_its_card() {
        let driver = |version: &str, card: &str| Minimums::built_in().driver(version, card);
        for version in ["582.78", "610.88", "616.56", "621.47"] {
            assert_eq!(driver(version, GEFORCE), Standing::Current, "{version}");
        }
        assert_eq!(driver("610.60", GEFORCE), Standing::TooOld("610.88".to_owned()));
        assert_eq!(driver("616.02", GEFORCE), Standing::TooOld("616.56".to_owned()));
        assert_eq!(driver("616.56", WORKSTATION), Standing::TooOld("616.92".to_owned()));
        assert_eq!(driver("596.86", WORKSTATION), Standing::Current);
        assert_eq!(driver("596.86", GEFORCE), Standing::Unsupported, "NVIDIA names no GeForce fix on R595");
        for version in ["572.16", "527.41", "605.10", "630.10", "unknown", "", "621.4", "0.0"] {
            assert_eq!(driver(version, GEFORCE), Standing::Unsupported, "{version:?}");
        }
    }

    #[test]
    fn the_apps_own_list_has_a_laptop_that_may_host_and_no_driver_too_old_for_the_job_image() {
        let own = Minimums::built_in();
        assert_eq!(own.windows(&own.a_current_windows(), TODAY), Standing::Current);
        for card in [GEFORCE, WORKSTATION] {
            assert_eq!(own.driver(&own.a_current_driver(), card), Standing::Current);
        }
        let cuda = driver(crate::drivers::min_nvidia_driver()).unwrap();
        assert!(own.drivers.iter().all(|branch| branch.from > cuda), "the job image needs {cuda:?}");
    }

    fn list(version: &str, revision: u32, geforce: &str) -> Vec<u8> {
        format!(
            r#"{{"version":"{version}","windows":[{{"build":26200,"revision":{revision},"home":"2027-10-12","business":"2028-10-10","sources":["https://example.org"]}}],
                "drivers":[{{"branch":"R620","from":"620.00","below":"625.00","geforce":"{geforce}","sources":["https://example.org"]}}]}}"#
        )
        .into_bytes()
    }

    #[test]
    fn a_newer_list_raises_a_minimum_and_never_lowers_one_below_the_apps() {
        let own = Minimums::built_in();
        let raised = own.raised_by(&Minimums::parse(&list("2027-01-20", 11_000, "622.10")).unwrap());
        assert_eq!(raised.version(), "2027-01-20");
        assert_eq!(raised.windows(&windows(26_200, 10_253, "Core"), TODAY), Standing::TooOld("26200.11000".to_owned()));
        assert_eq!(raised.driver("621.47", GEFORCE), Standing::TooOld("622.10".to_owned()));
        assert_eq!(raised.driver("616.56", GEFORCE), Standing::Unsupported, "a branch it leaves out is over");
        assert_eq!(raised.driver("621.47", WORKSTATION), Standing::Unsupported);

        let lower = own.raised_by(&Minimums::parse(&list("2027-01-20", 1, "620.01")).unwrap());
        assert_eq!(lower.windows(&windows(26_200, 10_075, "Core"), TODAY), Standing::TooOld("26200.10248".to_owned()));
        assert_eq!(lower.driver("621.40", GEFORCE), Standing::TooOld("621.47".to_owned()));

        assert_eq!(&own.raised_by(&Minimums::parse(&list("2026-12-27", 99_999, "624.99")).unwrap()), own, "an old one");
    }

    #[test]
    fn a_list_counts_only_signed_and_whole() {
        let signing = SigningKey::from_bytes(&[7; 32]);
        let key = signing.verifying_key().to_bytes();
        let bytes = list("2027-01-20", 11_000, "622.10");
        let signature = signing.sign(&bytes).to_bytes();
        assert_eq!(Minimums::verify(&bytes, &signature, &key).unwrap().version(), "2027-01-20");
        let changed = list("2027-01-20", 1, "622.10");
        assert_eq!(Minimums::verify(&changed, &signature, &key), Err(BlocklistError::BadSignature));

        // The blocklist is signed with the same key: neither passes for the other.
        let blocked = br#"{"version":"2027-01-20","names":[],"hashes":[],"pools":[]}"#;
        assert!(matches!(
            Minimums::verify(blocked, &signing.sign(blocked).to_bytes(), &key),
            Err(BlocklistError::Invalid(_))
        ));
        assert!(matches!(blocklist::verify(&bytes, &signature, &key), Err(BlocklistError::Invalid(_))));

        for wrong in [
            String::from_utf8(bytes.clone()).unwrap().replace("https://example.org", "a blog"),
            String::from_utf8(bytes.clone()).unwrap().replace("2027-10-12", "soon"),
            String::from_utf8(bytes).unwrap().replace("622.10", "616.56"),
        ] {
            assert!(Minimums::parse(wrong.as_bytes()).is_err(), "{wrong}");
        }
    }
}
