//! The checks, kept between self-tests (ADR 0107): one list, run each day and after any change. While one of them fails, no
//! new job is taken, so a renter never meets it.

use std::path::Path;

use idleo_release::channel::Check;
use serde::{Deserialize, Serialize};

/// How long a full run stands.
const EVERY_SECS: i64 = 24 * 60 * 60;
/// How soon a failing list is looked at again, so that a fix is noticed.
const AGAIN_AFTER_FAILURE_SECS: i64 = 60 * 60;
const FILE: &str = "checks.json";
/// A check only a full run makes: a report that has it is a whole list.
const ONLY_IN_FULL: &str = "network_lockdown";

/// The list as last found. Times are unix seconds.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Checks {
    /// When the whole list was last run.
    #[serde(default)]
    pub at: Option<i64>,
    /// When any of it was.
    #[serde(default)]
    pub tried: Option<i64>,
    /// The versions it was run on: another means something changed.
    #[serde(default)]
    pub stamp: String,
    /// Each check, as it was last found.
    #[serde(default)]
    pub results: Vec<Check>,
}

impl Checks {
    /// What was kept in `dir`, or nothing.
    #[must_use]
    pub fn load(dir: &Path) -> Self {
        std::fs::read(dir.join(FILE)).ok().and_then(|bytes| serde_json::from_slice(&bytes).ok()).unwrap_or_default()
    }

    /// Keeps it in `dir`; one that can't be written is only run again sooner.
    pub fn save(&self, dir: &Path) {
        if let Ok(bytes) = serde_json::to_vec(self)
            && let Err(e) = std::fs::write(dir.join(FILE), bytes)
        {
            tracing::warn!(error = %e, "the checks couldn't be kept");
        }
    }

    /// Takes in a self-test's answers. Each one replaces what was known of it; one it didn't run keeps its last answer.
    pub fn note(&mut self, found: &[crate::self_test::Check], now: i64) {
        for check in found {
            let kept = Check { name: check.name.clone(), passed: check.passed, detail: check.detail.clone() };
            match self.results.iter_mut().find(|result| result.name == check.name) {
                Some(result) => *result = kept,
                None => self.results.push(kept),
            }
        }
        self.tried = Some(now);
        if found.iter().any(|check| check.name == ONLY_IN_FULL) {
            self.at = Some(now);
        }
    }

    /// The names of the checks that fail.
    #[must_use]
    pub fn failed(&self) -> Vec<String> {
        self.results.iter().filter(|check| !check.passed).map(|check| check.name.clone()).collect()
    }

    /// Whether the whole list should run again: a day has passed, something changed, or a failure may have been fixed.
    #[must_use]
    pub fn due(&self, stamp: &str, now: i64) -> bool {
        self.stamp != stamp
            || self.at.is_none_or(|at| now - at >= EVERY_SECS)
            || (!self.failed().is_empty() && self.tried.is_none_or(|tried| now - tried >= AGAIN_AFTER_FAILURE_SECS))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn found(name: &str, passed: bool) -> crate::self_test::Check {
        crate::self_test::Check { name: name.to_owned(), passed, detail: String::new(), took_ms: 0 }
    }

    #[test]
    fn a_failure_stays_until_a_run_passes_it_and_is_looked_at_again_within_the_hour() {
        let mut checks = Checks::default();
        assert!(checks.due("a", 0));
        checks.note(&[found("disk", false), found("network_lockdown", true)], 100);
        "a".clone_into(&mut checks.stamp);
        assert_eq!(checks.failed(), ["disk"]);
        assert!(!checks.due("a", 100 + 60), "just looked");
        assert!(checks.due("a", 100 + AGAIN_AFTER_FAILURE_SECS));
        // A quick run that passes it clears it, and isn't a full one.
        checks.note(&[found("disk", true)], 200);
        assert_eq!(checks.failed(), Vec::<String>::new());
        assert_eq!(checks.at, Some(100));
        assert!(!checks.due("a", 100 + EVERY_SECS - 1));
        assert!(checks.due("a", 100 + EVERY_SECS));
        assert!(checks.due("b", 101), "something changed");
    }
}
