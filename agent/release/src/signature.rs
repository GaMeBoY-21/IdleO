//! The check an installed program makes of the ones about to replace it (ADR 0094): if the running one is signed, the new
//! ones must be signed too, trusted by Windows, timestamped, and by the same publisher. Beside the manifest's Ed25519
//! signature and each file's hash, never in their place.
//!
//! An unsigned running program asks nothing: development builds, and every release until there is a certificate.

use std::io;
use std::path::{Path, PathBuf};
use std::sync::Arc;

/// Who signed a program whose signature Windows trusts.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Signature {
    /// The name on the certificate, as Windows shows it.
    pub publisher: String,
    /// Countersigned by a timestamp server, so it holds after the certificate ends.
    pub timestamped: bool,
}

/// What Windows says of a program's signature.
pub trait Signatures: Send + Sync {
    /// `None` for a program that isn't signed.
    ///
    /// # Errors
    /// If it is signed and Windows doesn't trust it: changed since, revoked, or from an authority it doesn't know.
    fn of(&self, program: &Path) -> io::Result<Option<Signature>>;
}

/// Windows' own answer (`WinVerifyTrust`). Elsewhere nothing is signed: the app runs only on Windows.
pub struct Authenticode;

impl Signatures for Authenticode {
    #[cfg(windows)]
    fn of(&self, program: &Path) -> io::Result<Option<Signature>> {
        Ok(agent_windows::signature(program)?
            .map(|found| Signature { publisher: found.publisher, timestamped: found.timestamped }))
    }

    #[cfg(not(windows))]
    fn of(&self, _program: &Path) -> io::Result<Option<Signature>> {
        Ok(None)
    }
}

/// The publisher a release may move to, baked in by the last release before the move (`IDLEO_SIGN_NEXT_PUBLISHER`).
const NEXT_PUBLISHER: Option<&str> = option_env!("IDLEO_SIGN_NEXT_PUBLISHER");

/// What the running program demands of its successors.
#[derive(Clone)]
pub struct SignatureGate {
    signatures: Arc<dyn Signatures>,
    running: PathBuf,
    next_publisher: Option<String>,
}

impl SignatureGate {
    /// This program's own demand, asked of Windows.
    #[must_use]
    pub fn of_this_program() -> Self {
        Self::new(Arc::new(Authenticode), std::env::current_exe().unwrap_or_default())
    }

    /// The demand of the program at `running`.
    #[must_use]
    pub fn new(signatures: Arc<dyn Signatures>, running: PathBuf) -> Self {
        let next_publisher = NEXT_PUBLISHER.map(str::to_owned).filter(|name| !name.is_empty());
        Self { signatures, running, next_publisher }
    }

    /// The same demand, also accepting `publisher`.
    #[must_use]
    pub fn also_accepting(mut self, publisher: &str) -> Self {
        self.next_publisher = Some(publisher.to_owned());
        self
    }

    /// Whether every one of `programs` may replace the running one.
    ///
    /// # Errors
    /// The first that may not, and why.
    pub fn may_replace(&self, programs: &[PathBuf]) -> Result<(), String> {
        let running = self
            .signatures
            .of(&self.running)
            .map_err(|e| format!("this program's own signature can't be checked: {e}"))?;
        let Some(running) = running else { return Ok(()) };
        for program in programs {
            let name = program.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default();
            let found = self
                .signatures
                .of(program)
                .map_err(|e| format!("{name}'s signature isn't trusted: {e}"))?
                .ok_or_else(|| format!("{name} isn't signed, and this program is"))?;
            if found.publisher != running.publisher && Some(&found.publisher) != self.next_publisher.as_ref() {
                return Err(format!("{name} is signed by {}, not by {}", found.publisher, running.publisher));
            }
            if !found.timestamped {
                return Err(format!("{name}'s signature has no timestamp"));
            }
        }
        Ok(())
    }
}

/// Stand-ins for tests: what Windows would say, by a file's name and contents.
#[cfg(any(test, feature = "fakes"))]
pub mod fake {
    use super::{Path, Signature, Signatures, io};

    /// A "signed" program says so in its first line: `signed:<publisher>`, `unstamped:<publisher>` or `broken`.
    pub struct ByContents;

    impl Signatures for ByContents {
        fn of(&self, program: &Path) -> io::Result<Option<Signature>> {
            let text = String::from_utf8_lossy(&std::fs::read(program)?).into_owned();
            let line = text.lines().next().unwrap_or_default();
            if line == "broken" {
                return Err(io::Error::other("changed since it was signed"));
            }
            let signed = line.strip_prefix("signed:").map(|publisher| (publisher, true));
            let found = signed.or_else(|| line.strip_prefix("unstamped:").map(|publisher| (publisher, false)));
            Ok(found.map(|(publisher, timestamped)| Signature { publisher: publisher.to_owned(), timestamped }))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn gate(dir: &Path, running: &str) -> SignatureGate {
        let path = dir.join("running.exe");
        std::fs::write(&path, running).unwrap();
        SignatureGate::new(Arc::new(fake::ByContents), path)
    }

    fn program(dir: &Path, name: &str, contents: &str) -> PathBuf {
        let path = dir.join(name);
        std::fs::write(&path, contents).unwrap();
        path
    }

    #[test]
    fn a_signed_program_takes_only_its_own_publishers_timestamped_successors() {
        let dir = tempfile::tempdir().unwrap();
        let gate = gate(dir.path(), "signed:Publisher");
        let good = program(dir.path(), "good.exe", "signed:Publisher");
        assert_eq!(gate.may_replace(std::slice::from_ref(&good)), Ok(()));
        for (contents, why) in [
            ("plain", "isn't signed"),
            ("signed:Somebody Else", "not by Publisher"),
            ("unstamped:Publisher", "no timestamp"),
            ("broken", "isn't trusted"),
        ] {
            let bad = program(dir.path(), "bad.exe", contents);
            let refused = gate.may_replace(&[good.clone(), bad]).unwrap_err();
            assert!(refused.contains(why) && refused.contains("bad.exe"), "{contents}: {refused}");
        }
        let next = program(dir.path(), "next.exe", "signed:Publisher Ltd");
        assert!(gate.may_replace(std::slice::from_ref(&next)).is_err());
        assert_eq!(gate.also_accepting("Publisher Ltd").may_replace(&[next]), Ok(()), "told before the move");
    }

    #[test]
    fn an_unsigned_program_asks_nothing_and_a_broken_one_takes_nothing() {
        let dir = tempfile::tempdir().unwrap();
        let plain = program(dir.path(), "new.exe", "plain");
        assert_eq!(gate(dir.path(), "plain").may_replace(std::slice::from_ref(&plain)), Ok(()));
        assert!(gate(dir.path(), "broken").may_replace(&[plain]).is_err());
    }
}
