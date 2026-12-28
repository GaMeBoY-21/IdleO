//! A renter's secrets in their job (ADR 0088): each a file in `/run/secrets`, and a variable of the same name if they asked.
//!
//! They live in the runner's memory and in a `ramfs` made for the one container, which the kernel never writes to swap, and
//! nowhere else: never in the container's arguments or environment as `nerdctl` keeps them on disk, never on the scratch disk,
//! never in a log. A variable is set by the container's own shell, which reads the file and then becomes the job. What a job
//! prints is masked: its secrets' values become [`MASK`] before a line reaches the log.
//!
//! None of this hides a secret from the laptop's owner, who could read their own machine's memory; the page that saves one says
//! so.

use std::collections::BTreeSet;
use std::path::{Path, PathBuf};

use jobcore::protocol::JobSecret;

/// Where a job finds its secrets, one file for each.
pub const IN_CONTAINER: &str = "/run/secrets";
/// Where the runner mounts each container's, a folder for each attempt.
pub const ON_HOST: &str = "/run/idleo/secrets";
/// What stands in the log for a secret's value.
pub const MASK: &str = "[secret hidden]";
/// The most secrets one job gets.
pub const MOST: usize = 10;
/// The longest value, in bytes.
pub const LONGEST: usize = 8 * 1024;
/// A value, or a line of one, shorter than this isn't masked: it would blank ordinary words. The control plane takes no
/// shorter value.
const SHORTEST_MASKED: usize = 8;

/// The shell's part in a variable: each name given is set from its file, then the job runs in the shell's place. The names
/// are checked ([`check`]) and are the shell's own arguments, never part of the script.
const EXPORT: &str = r#"while [ "$1" != -- ]; do export "$1=$(cat "/run/secrets/$1")"; shift; done; shift; exec "$@""#;

/// Whether `name` may be a secret's: a file and a variable, and nothing a path or a shell could be told with.
fn name_ok(name: &str) -> bool {
    (1..=64).contains(&name.len())
        && name.starts_with(|first: char| first.is_ascii_uppercase())
        && name.bytes().all(|b| b.is_ascii_uppercase() || b.is_ascii_digit() || b == b'_')
}

/// The secrets of a start, looked at before anything is made.
///
/// # Errors
/// What's wrong with them, without a name or a value.
pub fn check(secrets: &[JobSecret]) -> Result<(), String> {
    if secrets.len() > MOST {
        return Err(format!("a job gets at most {MOST} secrets"));
    }
    let names: BTreeSet<&str> = secrets.iter().map(|secret| secret.name.as_str()).collect();
    if names.len() != secrets.len() || !secrets.iter().all(|secret| name_ok(&secret.name)) {
        return Err("a secret's name isn't valid".to_owned());
    }
    if secrets
        .iter()
        .any(|secret| secret.value.is_empty() || secret.value.len() > LONGEST || secret.value.contains('\0'))
    {
        return Err("a secret's value isn't valid".to_owned());
    }
    Ok(())
}

/// The command that sets the variables asked for and then becomes `command`; `command` itself when none is asked for.
#[must_use]
pub fn with_variables(secrets: &[JobSecret], command: Vec<String>) -> Vec<String> {
    let names: Vec<String> =
        secrets.iter().filter(|secret| secret.variable).map(|secret| secret.name.clone()).collect();
    if names.is_empty() {
        return command;
    }
    let mut wrapped = vec!["/bin/sh".to_owned(), "-c".to_owned(), EXPORT.to_owned(), "idleo".to_owned()];
    wrapped.extend(names);
    wrapped.push("--".to_owned());
    wrapped.extend(command);
    wrapped
}

/// One attempt's folder of secret files on the runner's side.
#[must_use]
pub fn folder(key: &str) -> PathBuf {
    Path::new(ON_HOST).join(key)
}

/// Writes each secret into `folder`, which must be the attempt's own `ramfs`: files anyone in the container may read and
/// nobody there may change, in a folder only root reaches on the runner's side.
///
/// # Errors
/// If one can't be written.
pub fn write(folder: &Path, secrets: &[JobSecret]) -> Result<(), String> {
    use std::io::Write as _;
    use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
    let failed = |e: std::io::Error| format!("the job's secrets couldn't be written: {e}");
    for secret in secrets {
        let mut file = std::fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o444)
            .open(folder.join(&secret.name))
            .map_err(failed)?;
        file.set_permissions(std::fs::Permissions::from_mode(0o444)).map_err(failed)?;
        file.write_all(secret.value.as_bytes()).map_err(failed)?;
    }
    std::fs::set_permissions(folder, std::fs::Permissions::from_mode(0o555)).map_err(failed)
}

/// What to hide in a job's log: its secrets' values, and each line of one with several.
#[derive(Clone, Default)]
pub struct Mask {
    /// Longest first, so a value inside another never leaves the longer one's ends showing.
    values: Vec<Vec<u8>>,
}

impl std::fmt::Debug for Mask {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Mask").finish_non_exhaustive()
    }
}

impl Mask {
    /// A mask for these secrets.
    #[must_use]
    pub fn new(secrets: &[JobSecret]) -> Self {
        let mut values: Vec<Vec<u8>> = secrets
            .iter()
            .flat_map(|secret| std::iter::once(secret.value.trim()).chain(secret.value.lines().map(str::trim)))
            .filter(|value| value.len() >= SHORTEST_MASKED)
            .map(|value| value.as_bytes().to_vec())
            .collect();
        values.sort_by(|a, b| b.len().cmp(&a.len()).then_with(|| a.cmp(b)));
        values.dedup();
        Self { values }
    }

    /// `line` with every value in it replaced.
    #[must_use]
    pub fn hide(&self, line: Vec<u8>) -> Vec<u8> {
        if !self.values.iter().any(|value| find(&line, value).is_some()) {
            return line;
        }
        let mut hidden = Vec::with_capacity(line.len());
        let mut at = 0;
        while at < line.len() {
            if let Some(value) = self.values.iter().find(|value| line[at..].starts_with(value)) {
                hidden.extend_from_slice(MASK.as_bytes());
                at += value.len();
            } else {
                hidden.push(line[at]);
                at += 1;
            }
        }
        hidden
    }

    /// The same for a line of the runner's own, which may quote what the job said.
    #[must_use]
    pub fn hide_text(&self, text: &str) -> String {
        if self.values.is_empty() {
            return text.to_owned();
        }
        String::from_utf8_lossy(&self.hide(text.as_bytes().to_vec())).into_owned()
    }

    /// Where a line too long to keep whole may be cut, at most at `limit`: before a value that `limit` would cut in two, so
    /// neither half is ever written on its own. `limit` when a value starts at the very beginning and is longer than that.
    #[must_use]
    pub fn cut(&self, line: &[u8], limit: usize) -> usize {
        let limit = limit.min(line.len());
        let reach = self.values.first().map_or(0, Vec::len);
        (limit.saturating_sub(reach)..limit)
            .find(|start| {
                *start > 0
                    && self.values.iter().any(|value| {
                        let shown = &line[*start..(*start + value.len()).min(line.len())];
                        start + value.len() > limit && value.starts_with(shown)
                    })
            })
            .unwrap_or(limit)
    }
}

fn find(line: &[u8], value: &[u8]) -> Option<usize> {
    line.windows(value.len()).position(|window| window == value)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn secret(name: &str, value: &str, variable: bool) -> JobSecret {
        JobSecret { name: name.to_owned(), value: value.to_owned(), variable }
    }

    #[test]
    fn a_name_is_a_file_and_a_variable_and_nothing_a_path_or_a_shell_could_be_told_with() {
        assert!(check(&[secret("HF_TOKEN", "hf_madeupvalue", true)]).is_ok());
        for bad in ["", "hf_token", "1ST", "../X", "A/B", "A B", "A=B", "A$(id)", "--", "Ä", &"A".repeat(65)] {
            assert!(check(&[secret(bad, "hf_madeupvalue", false)]).is_err(), "{bad}");
        }
        assert!(check(&[secret("A", "long enough", false), secret("A", "long enough", false)]).is_err());
        assert!(check(&[secret("A", "", false)]).is_err());
        assert!(check(&[secret("A", "nul\0inside", false)]).is_err());
        assert!(check(&[secret("A", &"x".repeat(LONGEST + 1), false)]).is_err());
        let why = check(&[secret("lower", "hf_madeupvalue", false)]).unwrap_err();
        assert!(!why.contains("lower") && !why.contains("hf_"), "{why}");
    }

    #[test]
    fn the_shell_sets_each_variable_from_its_file_and_becomes_the_job_with_its_arguments_untouched() {
        let folder = tempfile::tempdir().unwrap();
        let secrets = [
            secret("HF_TOKEN", "it's \"quoted\" $(id) `id` \\n", true),
            secret("ONLY_A_FILE", "never a variable", false),
        ];
        write(folder.path(), &secrets).unwrap();
        let job = ["/bin/sh", "-c", r#"printf '%s|%s|%s|%s' "$HF_TOKEN" "$ONLY_A_FILE" "$1" "$#""#, "x", "a  b", ""];
        let mut command = with_variables(&secrets, job.iter().map(|part| (*part).to_owned()).collect());
        assert!(!command.join(" ").contains("quoted"), "no value is in the command: {command:?}");
        // The test has no /run/secrets: the same script, reading the test's folder.
        command[2] = command[2].replace(IN_CONTAINER, &folder.path().to_string_lossy());
        let out = std::process::Command::new(&command[0]).args(&command[1..]).output().unwrap();
        assert_eq!(String::from_utf8_lossy(&out.stdout), "it's \"quoted\" $(id) `id` \\n||a  b|2", "{out:?}");
        // The folder can be deleted again.
        set_writable(folder.path());
    }

    fn set_writable(folder: &Path) {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(folder, std::fs::Permissions::from_mode(0o755)).unwrap();
    }

    #[test]
    fn a_job_with_no_variable_asked_for_runs_as_it_always_did() {
        let command = vec!["/opt/idleo/run.sh".to_owned()];
        assert_eq!(with_variables(&[secret("A", "long enough", false)], command.clone()), command);
        assert_eq!(with_variables(&[], command.clone()), command);
    }

    #[test]
    fn values_and_the_lines_of_a_long_one_are_hidden_and_nothing_else_is() {
        let key = "-----BEGIN KEY-----\nMADEUPLINEONE\nMADEUPLINETWO\n-----END KEY-----\n";
        let mask =
            Mask::new(&[secret("A", "hf_madeupvalue", false), secret("B", key, false), secret("C", "ab", false)]);
        assert_eq!(mask.hide_text("token=hf_madeupvalue, hf_madeupvalue!"), format!("token={MASK}, {MASK}!"));
        assert_eq!(mask.hide_text("MADEUPLINETWO"), MASK);
        assert_eq!(mask.hide_text(key.trim()), MASK, "the whole of it is one");
        assert_eq!(mask.hide_text("about hf_madeup"), "about hf_madeup");
        assert_eq!(Mask::default().hide_text("hf_madeupvalue"), "hf_madeupvalue");
        let nested = Mask::new(&[secret("A", "madeup-1", false), secret("B", "xx-madeup-1-yy", false)]);
        assert_eq!(nested.hide_text("xx-madeup-1-yy madeup-1"), format!("{MASK} {MASK}"));
        assert!(!format!("{mask:?}").contains("madeup"));
    }

    #[test]
    fn a_line_too_long_to_keep_whole_is_never_cut_inside_a_value() {
        let mask = Mask::new(&[secret("A", "hf_madeupvalue", false)]);
        let line = b"0123456789hf_madeupvalue and more".to_vec();
        assert_eq!(mask.cut(&line, 15), 10, "before the value");
        assert_eq!(mask.cut(&line, 10), 10);
        assert_eq!(mask.cut(&line, 24), 24, "just after it");
        assert_eq!(mask.cut(b"0123456789hf_made", 17), 10, "the rest of it may still come");
        assert_eq!(Mask::default().cut(&line, 15), 15);
    }
}
