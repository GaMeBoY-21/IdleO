//! What the agent still owes the control plane, on disk: `outbox/<host id>/` in the agent's folder, one file per message,
//! from when it's queued until it's acked. A usage report is one of billing's two witnesses (ADR 0017), so a restart, a crash
//! or an update between a minute's end and its ack must not lose it.
//!
//! - **Kept:** `SessionStatus`, `UsageReport`, `AbuseSignal` (the supervisor's), `SetPause`, `SelfTestReport` and
//!   `SelfTestProgress` (the host's). Not kept: `Leave` (an uninstall waits for its answer, and one sent by a later run would
//!   remove a machine that was linked again), `UpdateResult` (the update's own state file reports it again), and what's
//!   asked afresh on every stream.
//! - **Order:** files are numbered, so messages go out again in the order they were queued, whatever the wall clock did.
//! - **Sending twice is safe:** a message keeps its `message_id`, and the control plane records each once.
//! - **One host's only:** a machine linked again as another host never sends the old one's messages; they're deleted.
//! - **A disk that can't be written never stops a job:** the message stays in memory, as a log line says.

use std::collections::HashMap;
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, PoisonError};

use agent_proto::v1::OpenStreamRequest;
use agent_proto::v1::open_stream_request::Body;
use prost::Message;
use uuid::Uuid;

/// The folder's name in the agent's folder.
pub const OUTBOX_DIR: &str = "outbox";
/// A file still being written: never read, and cleared at the next start.
const PARTIAL: &str = "tmp";
const KEPT: &str = "msg";

/// The messages waiting for an ack, on disk.
#[derive(Debug)]
pub struct Outbox {
    dir: PathBuf,
    files: Mutex<Files>,
}

#[derive(Debug, Default)]
struct Files {
    next: u64,
    by_message: HashMap<String, PathBuf>,
}

/// What was waiting when the agent last stopped, in the order it was queued.
#[derive(Debug, Default)]
pub struct Waiting {
    /// The supervisor's: statuses, usage reports and abuse signals.
    pub sessions: Vec<OpenStreamRequest>,
    /// The host's: a pause and self-test results.
    pub host: Vec<OpenStreamRequest>,
}

impl Outbox {
    /// Opens `host_id`'s outbox in the agent's folder, with what was waiting in it. A file that can't be read as a message
    /// is deleted with a warning: it could never be sent.
    ///
    /// # Errors
    /// If the folder can't be made or listed.
    pub fn open(data_dir: &Path, host_id: Uuid) -> io::Result<(Arc<Self>, Waiting)> {
        let root = data_dir.join(OUTBOX_DIR);
        let dir = root.join(host_id.to_string());
        let mut builder = fs::DirBuilder::new();
        builder.recursive(true);
        #[cfg(unix)]
        std::os::unix::fs::DirBuilderExt::mode(&mut builder, 0o700);
        builder.create(&dir)?;
        for other in fs::read_dir(&root)? {
            let path = other?.path();
            if path != dir {
                tracing::info!("deleting the messages of a host this machine no longer is");
                fs::remove_dir_all(&path)?;
            }
        }

        let mut found = Vec::new();
        for entry in fs::read_dir(&dir)? {
            let path = entry?.path();
            let number = path.file_stem().and_then(|stem| stem.to_str()).and_then(|stem| stem.parse::<u64>().ok());
            match number.filter(|_| path.extension().is_some_and(|extension| extension == KEPT)) {
                Some(number) => found.push((number, path)),
                None => delete(&path),
            }
        }
        found.sort();

        let mut files = Files::default();
        let mut waiting = Waiting::default();
        for (number, path) in found {
            files.next = number + 1;
            let message = fs::read(&path)
                .map_err(|e| e.to_string())
                .and_then(|bytes| OpenStreamRequest::decode(bytes.as_slice()).map_err(|e| e.to_string()));
            let list = match &message {
                Ok(message) => match owner(message) {
                    Some(Owner::Sessions) => Some(&mut waiting.sessions),
                    Some(Owner::Host) => Some(&mut waiting.host),
                    None => None,
                },
                Err(_) => None,
            };
            if let (Some(list), Ok(message)) = (list, message) {
                files.by_message.insert(message.message_id.clone(), path);
                list.push(message);
            } else {
                tracing::warn!(file = %path.display(), "a waiting message couldn't be read; deleting it");
                delete(&path);
            }
        }
        Ok((Arc::new(Self { dir, files: Mutex::new(files) }), waiting))
    }

    /// Keeps a message until [`Outbox::remove`]: written whole and flushed, then renamed into place. One that isn't kept
    /// (see the module) is left alone.
    pub fn keep(&self, message: &OpenStreamRequest) {
        if owner(message).is_none() {
            return;
        }
        let mut files = self.files.lock().unwrap_or_else(PoisonError::into_inner);
        let number = files.next;
        files.next += 1;
        let path = self.dir.join(format!("{number:020}.{KEPT}"));
        match write(&path, &message.encode_to_vec()) {
            Ok(()) => {
                files.by_message.insert(message.message_id.clone(), path);
            }
            Err(e) => {
                tracing::warn!(error = %e, "a message for the control plane couldn't be saved; it's only in memory until it's acked");
            }
        }
    }

    /// The control plane has the message, or it no longer matters.
    pub fn remove(&self, message_id: &str) {
        let path = self.files.lock().unwrap_or_else(PoisonError::into_inner).by_message.remove(message_id);
        if let Some(path) = path {
            delete(&path);
        }
    }
}

enum Owner {
    Sessions,
    Host,
}

/// Whose queue a kept message belongs to; `None` for one that isn't kept.
fn owner(message: &OpenStreamRequest) -> Option<Owner> {
    match message.body.as_ref()? {
        Body::SessionStatus(_) | Body::UsageReport(_) | Body::AbuseSignal(_) => Some(Owner::Sessions),
        Body::SetPause(_)
        | Body::SetEmergencyStop(_)
        | Body::SelfTestReport(_)
        | Body::SelfTestProgress(_)
        | Body::GpuHealthReport(_) => Some(Owner::Host),
        Body::Hello(_)
        | Body::Heartbeat(_)
        | Body::OfferReply(_)
        | Body::Ack(_)
        | Body::Leave(_)
        | Body::UpdateResult(_)
        | Body::SpeedTestRequest(_) => None,
    }
}

fn write(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let partial = path.with_extension(PARTIAL);
    let mut file = OpenOptions::new().write(true).create(true).truncate(true).open(&partial)?;
    file.write_all(bytes)?;
    file.sync_all()?;
    drop(file);
    fs::rename(&partial, path)?;
    // So the rename itself survives a power cut. Windows can't open a folder to flush it; NTFS journals renames itself.
    #[cfg(unix)]
    if let Some(dir) = path.parent() {
        fs::File::open(dir)?.sync_all()?;
    }
    Ok(())
}

/// Deletes a file; one that stays is sent again after a restart, which is safe.
fn delete(path: &Path) {
    if let Err(e) = fs::remove_file(path)
        && e.kind() != io::ErrorKind::NotFound
    {
        tracing::warn!(error = %e, file = %path.display(), "a sent message's file couldn't be deleted");
    }
}

#[cfg(test)]
mod tests {
    use agent_proto::v1::{Leave, SelfTestReport, SetPause, UsageReport};

    use super::*;

    fn message(id: &str, body: Body) -> OpenStreamRequest {
        OpenStreamRequest { message_id: id.to_owned(), body: Some(body) }
    }

    fn usage(id: &str, minute: i32) -> OpenStreamRequest {
        message(id, Body::UsageReport(UsageReport { minute_index: Some(minute), ..UsageReport::default() }))
    }

    #[test]
    fn what_was_not_acked_is_there_after_a_restart_in_order() {
        let data = tempfile::tempdir().unwrap();
        let host = Uuid::now_v7();
        let (outbox, waiting) = Outbox::open(data.path(), host).unwrap();
        assert!(waiting.sessions.is_empty() && waiting.host.is_empty());
        for (id, minute) in [("z", 0), ("y", 1), ("x", 2)] {
            outbox.keep(&usage(id, minute));
        }
        outbox.keep(&message("pause", Body::SetPause(SetPause::default())));
        outbox.keep(&message("test", Body::SelfTestReport(SelfTestReport::default())));
        outbox.remove("y");
        drop(outbox);

        let (outbox, waiting) = Outbox::open(data.path(), host).unwrap();
        assert_eq!(
            waiting.sessions,
            [usage("z", 0), usage("x", 2)],
            "the same ids, so the control plane records each once"
        );
        assert_eq!(waiting.host.iter().map(|m| m.message_id.as_str()).collect::<Vec<_>>(), ["pause", "test"]);
        outbox.keep(&usage("w", 3));
        for id in ["z", "x", "pause", "test"] {
            outbox.remove(id);
        }
        drop(outbox);
        assert_eq!(
            Outbox::open(data.path(), host).unwrap().1.sessions,
            [usage("w", 3)],
            "an ack after a restart counts"
        );
    }

    #[test]
    fn a_goodbye_is_never_sent_by_a_later_run() {
        let data = tempfile::tempdir().unwrap();
        let host = Uuid::now_v7();
        Outbox::open(data.path(), host).unwrap().0.keep(&message("bye", Body::Leave(Leave {})));
        let waiting = Outbox::open(data.path(), host).unwrap().1;
        assert!(waiting.sessions.is_empty() && waiting.host.is_empty());
    }

    #[test]
    fn a_machine_linked_as_another_host_drops_the_old_ones_messages() {
        let data = tempfile::tempdir().unwrap();
        let old = Uuid::now_v7();
        Outbox::open(data.path(), old).unwrap().0.keep(&usage("a", 0));
        assert_eq!(Outbox::open(data.path(), Uuid::now_v7()).unwrap().1.sessions, Vec::new());
        assert_eq!(Outbox::open(data.path(), old).unwrap().1.sessions, Vec::new());
    }

    #[test]
    fn half_written_and_broken_files_are_cleared() {
        let data = tempfile::tempdir().unwrap();
        let host = Uuid::now_v7();
        Outbox::open(data.path(), host).unwrap().0.keep(&usage("a", 0));
        let dir = data.path().join(OUTBOX_DIR).join(host.to_string());
        fs::write(dir.join("00000000000000000001.tmp"), b"half").unwrap();
        fs::write(dir.join("00000000000000000002.msg"), b"\xff\xff\xff").unwrap();
        let waiting = Outbox::open(data.path(), host).unwrap().1;
        assert_eq!(waiting.sessions, [usage("a", 0)]);
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
    }
}
