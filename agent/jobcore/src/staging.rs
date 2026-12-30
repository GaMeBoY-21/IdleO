//! Staging a session's inputs (ADR 0019, ADR 0022): before the runner starts, while the attempt is PREPARING, the
//! supervisor downloads every uploaded file named in `StartSession.inputs` through the read grant into the attempt's
//! scratch folder, `input/{slot}/{name}`, keeping each file's path inside its input's folder, and checks each size.
//! Nothing is billed before minute 0, so a failure here costs the renter nothing: a file that can't be downloaded
//! ([`ObjectStore::download`] does the retrying, ADR 0097) fails the attempt with `input_unavailable`. It lives here,
//! not in a runner, so the agent and the container runner stage the same way.
//!
//! A file kept in pieces (ADR 0104) may still be arriving in storage: each piece is fetched once it's there
//! ([`Arrivals`] says when), checked against its length and SHA-256, and written at its place. A piece that doesn't match
//! is fetched again and never reaches the job; after [`PIECE_TRIES`] the attempt fails with `input_damaged`. The file
//! takes its name once it's whole. Waiting for a piece that isn't there yet has no time limit here: the control plane
//! decides when an upload has stopped.
//!
//! Only uploads are staged. A link input is fetched by the job itself, inside its sandbox where private networks
//! are blocked: the agent runs outside the sandbox and could reach the host's home network, so it never fetches a
//! renter's link.

use std::collections::{BTreeMap, BTreeSet, HashMap, VecDeque};
use std::future::Future;
use std::io::SeekFrom;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use agent_proto::v1::{FilePieces, InputPiece, InputRef};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncSeekExt, AsyncWriteExt};
use tokio::sync::Notify;
use tokio::task::JoinSet;

use crate::logs::LogWriter;
use crate::storage::{Grant, ObjectStore, hex};

/// How many files download at once: a model folder of many small files shouldn't wait on each one's round trip.
const PARALLEL: usize = 4;
/// How many times a piece is fetched before its file is given up as damaged.
pub const PIECE_TRIES: u32 = 3;
/// The largest piece an input may be kept in: each is held in memory while it's checked.
pub const MOST_PIECE_BYTES: i64 = 64 * 1024 * 1024;
/// The one way a piece is stored that this app reads.
const PLAIN: &str = "plain";
/// The longest path a file may have inside its input's folder, in bytes.
const MAX_PATH_BYTES: usize = 1_024;

/// One segment of a file's path: what the control plane stores upload paths as.
#[must_use]
pub fn valid_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 255
        && name != "."
        && name != ".."
        && name.bytes().all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-'))
}

/// A file's path inside its input's folder: one or more safe segments joined by `/`.
#[must_use]
pub fn valid_path(path: &str) -> bool {
    path.len() <= MAX_PATH_BYTES && path.split('/').all(valid_name)
}

/// The template's name for an input, as the job's folder and variables use it.
#[must_use]
pub fn valid_slot(slot: &str) -> bool {
    let mut bytes = slot.bytes();
    slot.len() <= 32
        && bytes.next().is_some_and(|first| first.is_ascii_lowercase())
        && bytes.all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b'_')
}

/// Checks the inputs against the proto's rules: each one valid, no path given twice in a slot, and no file where
/// another file's folder would be.
///
/// # Errors
/// Why they're invalid.
pub fn check(inputs: &[InputRef]) -> Result<(), String> {
    let mut paths: BTreeMap<&str, BTreeSet<&str>> = BTreeMap::new();
    for input in inputs {
        if input.prefix.is_empty() || !input.prefix.ends_with('/') || input.prefix.split('/').any(|part| part == "..") {
            return Err("an input's prefix must end in /".to_owned());
        }
        if !valid_slot(&input.slot) {
            return Err("an input's slot isn't a valid name".to_owned());
        }
        if !valid_path(&input.name) {
            return Err("an input's name isn't a safe path".to_owned());
        }
        if input.size_bytes < 0 {
            return Err("an input's size can't be below zero".to_owned());
        }
        if !(0..=MOST_PIECE_BYTES).contains(&input.piece_bytes) {
            return Err("an input's piece size isn't one this app takes".to_owned());
        }
        if !paths.entry(&input.slot).or_default().insert(&input.name) {
            return Err(format!("{}/{} is given twice", input.slot, input.name));
        }
    }
    for (slot, files) in &paths {
        for file in files {
            let folder = format!("{file}/");
            if files.range::<&str, _>(folder.as_str()..).next().is_some_and(|next| next.starts_with(&folder)) {
                return Err(format!("{slot}/{file} is both a file and a folder"));
            }
        }
    }
    Ok(())
}

/// Checks the inputs ([`check`]), and that the read grant covers every one.
///
/// # Errors
/// Why they're invalid or out of reach.
pub fn check_covered(inputs: &[InputRef], grant: Option<&Grant>) -> Result<(), String> {
    check(inputs)?;
    if inputs.is_empty() {
        return Ok(());
    }
    let grant = grant.ok_or("an input without a read grant")?;
    inputs.iter().try_for_each(|input| {
        grant.check(&key(input), false).map_err(|_| "the read grant doesn't cover an input".to_owned())
    })
}

/// Checks what's said of the pieces in storage: each of a file kept in pieces, and covered by the read grant.
///
/// # Errors
/// Why it's invalid or out of reach.
pub fn check_pieces(inputs: &[InputRef], files: &[FilePieces], grant: Option<&Grant>) -> Result<(), String> {
    let kept: HashMap<(&str, &str), u64> = inputs
        .iter()
        .filter(|input| input.piece_bytes > 0)
        .map(|input| ((input.slot.as_str(), input.name.as_str()), count(input)))
        .collect();
    for file in files {
        let pieces = *kept
            .get(&(file.slot.as_str(), file.name.as_str()))
            .ok_or("pieces of a file that isn't an input kept in pieces")?;
        for piece in &file.pieces {
            if piece.number == 0 || u64::from(piece.number) > pieces || piece.sha256.len() != 32 {
                return Err("a piece of an input isn't valid".to_owned());
            }
            grant
                .ok_or("an input without a read grant")?
                .check(&piece.key, false)
                .map_err(|_| "the read grant doesn't cover a piece of an input".to_owned())?;
        }
    }
    Ok(())
}

/// How many pieces a file kept in pieces has.
fn count(input: &InputRef) -> u64 {
    let size = u64::try_from(input.size_bytes).unwrap_or(0);
    u64::try_from(input.piece_bytes).ok().filter(|bytes| *bytes > 0).map_or(0, |bytes| size.div_ceil(bytes))
}

/// The pieces of an attempt's inputs that are in storage, as it's told of more: in its start, then as they land, and all
/// of them again after a reconnect. One already fetched isn't fetched again.
#[derive(Debug, Clone, Default)]
pub struct Arrivals {
    pieces: Arc<Mutex<Pieces>>,
    more: Arc<Notify>,
}

/// By slot, file and number.
type Pieces = HashMap<(String, String), BTreeMap<u32, InputPiece>>;

impl Arrivals {
    /// These are in storage.
    pub fn add(&self, files: &[FilePieces]) {
        let mut pieces = self.pieces.lock().unwrap_or_else(PoisonError::into_inner);
        for file in files {
            let known = pieces.entry((file.slot.clone(), file.name.clone())).or_default();
            for piece in &file.pieces {
                known.insert(piece.number, piece.clone());
            }
        }
        drop(pieces);
        // One staging waits on it, and a permit is kept when it isn't waiting yet.
        self.more.notify_one();
    }

    /// Every piece known of, by file.
    #[must_use]
    pub fn all(&self) -> Vec<FilePieces> {
        let pieces = self.pieces.lock().unwrap_or_else(PoisonError::into_inner);
        pieces
            .iter()
            .map(|((slot, name), known)| FilePieces {
                slot: slot.clone(),
                name: name.clone(),
                pieces: known.values().cloned().collect(),
            })
            .collect()
    }

    fn get(&self, input: &InputRef, number: u32) -> Option<InputPiece> {
        let pieces = self.pieces.lock().unwrap_or_else(PoisonError::into_inner);
        pieces.get(&(input.slot.clone(), input.name.clone()))?.get(&number).cloned()
    }
}

/// Why an input couldn't be staged. Never renter data.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StageError {
    /// It couldn't be fetched or written.
    Unavailable(String),
    /// A piece didn't match what was said of it, however often it was fetched.
    Damaged(String),
}

impl StageError {
    /// The code the attempt fails with.
    #[must_use]
    pub const fn code(&self) -> &'static str {
        match self {
            Self::Unavailable(_) => crate::protocol::code::INPUT_UNAVAILABLE,
            Self::Damaged(_) => crate::protocol::code::INPUT_DAMAGED,
        }
    }
}

impl std::fmt::Display for StageError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Unavailable(why) | Self::Damaged(why) => f.write_str(why),
        }
    }
}

impl std::error::Error for StageError {}

/// An input's object key.
#[must_use]
pub fn key(input: &InputRef) -> String {
    format!("{}{}", input.prefix, input.name)
}

/// A file kept in pieces, being put together.
struct Assembling {
    input: InputRef,
    /// Where it goes once it's whole.
    path: PathBuf,
    /// Where it's written until then: a name no input's file can have.
    part: PathBuf,
    /// Pieces not yet asked for, by number.
    wanted: BTreeSet<u32>,
    /// Pieces not yet written.
    left: u64,
}

/// What a task of staging brought.
enum Staged {
    Whole,
    /// A piece of the file at this place among those being put together.
    Piece(usize),
}

/// Downloads every input into `{folder}/input/{slot}/{name}`, a few files or pieces at a time, and returns each slot's
/// folder. A file kept in pieces is put together as `arrivals` says its pieces are in storage.
///
/// # Errors
/// Why an input couldn't be staged, after every try. Never renter data.
pub async fn stage(
    store: Arc<dyn ObjectStore>,
    inputs: &[InputRef],
    arrivals: &Arrivals,
    folder: &Path,
    logs: &LogWriter,
) -> Result<BTreeMap<String, PathBuf>, StageError> {
    let mut folders = BTreeMap::new();
    let mut totals: BTreeMap<String, (usize, u64)> = BTreeMap::new();
    for input in inputs {
        folders.insert(input.slot.clone(), folder.join("input").join(&input.slot));
        let total = totals.entry(input.slot.clone()).or_default();
        total.0 += 1;
        total.1 += u64::try_from(input.size_bytes).unwrap_or(0);
    }
    for path in folders.values() {
        tokio::fs::create_dir_all(path).await.map_err(|e| local(&e))?;
    }
    let mut whole = VecDeque::new();
    let mut assembling = Vec::new();
    for input in inputs {
        let path = folder.join("input").join(&input.slot).join(&input.name);
        if count(input) == 0 {
            whole.push_back((input.clone(), path));
        } else {
            assembling.push(start(input, path).await?);
        }
    }
    let mut running = JoinSet::new();
    let outcome = loop {
        while running.len() < PARALLEL {
            if let Some((input, path)) = whole.pop_front() {
                let store = Arc::clone(&store);
                running.spawn(async move { file(store, input, path).await.map(|()| Staged::Whole) });
            } else if let Some((index, number, piece)) = next_piece(&mut assembling, arrivals) {
                let wanted = &assembling[index];
                running.spawn(fetch_piece(Arc::clone(&store), wanted, number, piece, index));
            } else {
                break;
            }
        }
        let waiting = assembling.iter().any(|file| !file.wanted.is_empty());
        if running.is_empty() && !waiting {
            break Ok(());
        }
        tokio::select! {
            Some(done) = running.join_next() => match done {
                Ok(Ok(Staged::Whole)) => {}
                Ok(Ok(Staged::Piece(index))) => {
                    let file = &mut assembling[index];
                    file.left -= 1;
                    if file.left == 0
                        && let Err(error) = tokio::fs::rename(&file.part, &file.path).await
                    {
                        break Err(local(&error));
                    }
                }
                Ok(Err(error)) => break Err(error),
                Err(error) => break Err(StageError::Unavailable(format!("staging an input stopped: {error}"))),
            },
            () = arrivals.more.notified(), if waiting && running.len() < PARALLEL => {}
        }
    };
    if let Err(error) = outcome {
        running.shutdown().await;
        logs.line(match error {
            StageError::Unavailable(_) => "an input couldn't be downloaded",
            StageError::Damaged(_) => "a piece of an input arrived damaged, more than once",
        });
        return Err(error);
    }
    for (slot, (files, bytes)) in &totals {
        logs.line(format!("input {slot} staged: {files} file{}, {bytes} bytes", if *files == 1 { "" } else { "s" }));
    }
    Ok(folders)
}

fn local(error: &std::io::Error) -> StageError {
    StageError::Unavailable(format!("the input couldn't be written: {error}"))
}

/// The file a piece is written into, at its full size from the start, with its folders made.
async fn start(input: &InputRef, path: PathBuf) -> Result<Assembling, StageError> {
    if let Some(parent) = path.parent() {
        tokio::fs::create_dir_all(parent).await.map_err(|e| local(&e))?;
    }
    let name = path.file_name().unwrap_or_default().as_encoded_bytes();
    let part = path.with_file_name(format!("~{}.pieces", &hex(&Sha256::digest(name))[..16]));
    let size = u64::try_from(input.size_bytes).unwrap_or(0);
    tokio::fs::File::create(&part).await.map_err(|e| local(&e))?.set_len(size).await.map_err(|e| local(&e))?;
    let pieces = count(input);
    let last = u32::try_from(pieces).map_err(|_| StageError::Unavailable("an input has too many pieces".to_owned()))?;
    Ok(Assembling { input: input.clone(), path, part, wanted: (1..=last).collect(), left: pieces })
}

/// The next piece to fetch: the first, in the order of the inputs, that's in storage and not asked for.
fn next_piece(files: &mut [Assembling], arrivals: &Arrivals) -> Option<(usize, u32, InputPiece)> {
    for (index, file) in files.iter_mut().enumerate() {
        let found = file.wanted.iter().find_map(|number| arrivals.get(&file.input, *number));
        if let Some(piece) = found {
            file.wanted.remove(&piece.number);
            return Some((index, piece.number, piece));
        }
    }
    None
}

/// Fetches piece `number` of `file`, checks it, and writes it at its place.
fn fetch_piece(
    store: Arc<dyn ObjectStore>,
    file: &Assembling,
    number: u32,
    piece: InputPiece,
    index: usize,
) -> impl Future<Output = Result<Staged, StageError>> + Send + use<> {
    let part = file.part.clone();
    let size = u64::try_from(file.input.size_bytes).unwrap_or(0);
    let each = u64::try_from(file.input.piece_bytes).unwrap_or(0);
    let offset = u64::from(number - 1) * each;
    let length = each.min(size.saturating_sub(offset));
    async move {
        if piece.encoding != PLAIN {
            return Err(StageError::Unavailable("a piece is stored in a way this app doesn't read".to_owned()));
        }
        for tries in 1..=PIECE_TRIES {
            let body =
                store.fetch(&piece.key, length).await.map_err(|error| StageError::Unavailable(error.to_string()))?;
            match body {
                Some(body) if Sha256::digest(&body).as_slice() == piece.sha256.as_slice() => {
                    let mut out = tokio::fs::OpenOptions::new().write(true).open(&part).await.map_err(|e| local(&e))?;
                    out.seek(SeekFrom::Start(offset)).await.map_err(|e| local(&e))?;
                    out.write_all(&body).await.map_err(|e| local(&e))?;
                    out.flush().await.map_err(|e| local(&e))?;
                    return Ok(Staged::Piece(index));
                }
                _ => tracing::warn!(tries, number, "a piece didn't match what was said of it"),
            }
        }
        Err(StageError::Damaged(format!("piece {number} didn't match what was said of it")))
    }
}

/// One file, downloaded and checked, with its folders made; an empty one is written, not downloaded.
async fn file(store: Arc<dyn ObjectStore>, input: InputRef, path: PathBuf) -> Result<(), StageError> {
    if let Some(parent) = path.parent() {
        tokio::fs::create_dir_all(parent).await.map_err(|e| local(&e))?;
    }
    let expected = u64::try_from(input.size_bytes).unwrap_or(0);
    if expected == 0 {
        return tokio::fs::write(&path, b"").await.map_err(|e| local(&e));
    }
    let size = store.download(&key(&input), &path).await.map_err(|error| StageError::Unavailable(error.to_string()))?;
    if size != expected {
        let _ = tokio::fs::remove_file(&path).await;
        return Err(StageError::Unavailable(format!(
            "{}/{} is {size} bytes, not the {expected} expected",
            input.slot, input.name
        )));
    }
    Ok(())
}

/// Runs `staging` (the inputs, and the checkpoint to resume from), telling `report` how many bytes `store` has brought:
/// 0 at once, so it's known that this attempt says how far it has got, then every `every` that they have grown. The
/// control plane fails a start that stops moving, not one that is slow.
pub async fn reporting<T>(
    store: &dyn ObjectStore,
    every: Duration,
    mut report: impl FnMut(u64) + Send,
    staging: impl Future<Output = T> + Send,
) -> T {
    let mut told = store.arrived();
    report(told);
    tokio::pin!(staging);
    loop {
        tokio::select! {
            done = &mut staging => {
                let arrived = store.arrived();
                if arrived > told {
                    report(arrived);
                }
                return done;
            }
            () = tokio::time::sleep(every) => {
                let arrived = store.arrived();
                if arrived > told {
                    told = arrived;
                    report(told);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::testing::{MemoryStore, Objects};

    const UPLOAD: &str = "uploads/0190f3a2-0000-7000-8000-00000000000a/files/";

    fn input(slot: &str, name: &str, size: i64) -> InputRef {
        InputRef {
            prefix: UPLOAD.to_owned(),
            name: name.to_owned(),
            size_bytes: size,
            slot: slot.to_owned(),
            piece_bytes: 0,
        }
    }

    fn store(objects: &Objects) -> Arc<dyn ObjectStore> {
        Arc::new(MemoryStore::new(objects, &[UPLOAD], false))
    }

    async fn stage_one(
        objects: &Objects,
        input: InputRef,
        folder: &Path,
    ) -> Result<BTreeMap<String, PathBuf>, StageError> {
        stage(store(objects), &[input], &Arrivals::default(), folder, &LogWriter::discard()).await
    }

    const PIECES: &str = "uploads/0190f3a2-0000-7000-8000-00000000000a/pieces/train.jsonl/";

    /// A file of `body` kept in pieces of `each` bytes, and what's said of piece `number` once it's in storage.
    fn pieced(body: &[u8], each: usize) -> InputRef {
        let fits = |n: usize| i64::try_from(n).unwrap();
        InputRef { piece_bytes: fits(each), ..input("data", "train.jsonl", fits(body.len())) }
    }

    fn piece(body: &[u8], each: usize, number: u32) -> FilePieces {
        let start = (number as usize - 1) * each;
        let bytes = &body[start..body.len().min(start + each)];
        FilePieces {
            slot: "data".to_owned(),
            name: "train.jsonl".to_owned(),
            pieces: vec![InputPiece {
                number,
                key: format!("{PIECES}{number:05}"),
                stored_bytes: i64::try_from(bytes.len()).unwrap(),
                sha256: Sha256::digest(bytes).to_vec(),
                encoding: PLAIN.to_owned(),
            }],
        }
    }

    fn land(objects: &Objects, body: &[u8], each: usize, number: u32) {
        let start = (number as usize - 1) * each;
        let bytes = body[start..body.len().min(start + each)].to_vec();
        objects.lock().unwrap().insert(format!("{PIECES}{number:05}"), bytes);
    }

    fn pieces_store(objects: &Objects) -> Arc<dyn ObjectStore> {
        Arc::new(MemoryStore::new(objects, &[PIECES], false))
    }

    #[tokio::test(start_paused = true)]
    async fn a_file_is_put_together_as_its_pieces_land() {
        let body = b"0123456789abcdefghij-end";
        let objects = Objects::default();
        let arrivals = Arrivals::default();
        // The last piece is there first; the rest follow while staging waits.
        land(&objects, body, 10, 3);
        arrivals.add(&[piece(body, 10, 3)]);
        let folder = tempfile::tempdir().unwrap();
        let inputs = [pieced(body, 10)];
        let logs = LogWriter::discard();
        let staging = stage(pieces_store(&objects), &inputs, &arrivals, folder.path(), &logs);
        let later = async {
            for number in [1, 2] {
                tokio::time::sleep(Duration::from_secs(600)).await;
                assert!(!folder.path().join("input/data/train.jsonl").exists(), "not whole yet");
                land(&objects, body, 10, number);
                arrivals.add(&[piece(body, 10, number)]);
            }
        };

        let (staged, ()) = tokio::join!(staging, later);

        staged.unwrap();
        assert_eq!(std::fs::read(folder.path().join("input/data/train.jsonl")).unwrap(), body);
        assert_eq!(std::fs::read_dir(folder.path().join("input/data")).unwrap().count(), 1, "no part file left");
    }

    #[tokio::test(start_paused = true)]
    async fn a_piece_that_doesnt_match_never_reaches_the_job() {
        let body = b"0123456789abcdefghij";
        let folder = tempfile::tempdir().unwrap();
        for wrong in [&b"abcdefghiX"[..], b"short"] {
            let objects = Objects::default();
            land(&objects, body, 10, 1);
            objects.lock().unwrap().insert(format!("{PIECES}00002"), wrong.to_vec());
            let arrivals = Arrivals::default();
            arrivals.add(&[piece(body, 10, 1)]);
            arrivals.add(&[piece(body, 10, 2)]);

            let error =
                stage(pieces_store(&objects), &[pieced(body, 10)], &arrivals, folder.path(), &LogWriter::discard())
                    .await
                    .unwrap_err();

            assert_eq!(error.code(), "input_damaged");
            assert!(!folder.path().join("input/data/train.jsonl").exists());
        }
    }

    #[test]
    fn pieces_must_be_of_their_files_and_inside_the_read_grant() {
        let body = b"0123456789abcdefghij";
        let objects = Objects::default();
        let grant = MemoryStore::new(&objects, &[PIECES], false).grant();
        let inputs = [pieced(body, 10)];
        let good = piece(body, 10, 2);

        assert!(check_pieces(&inputs, std::slice::from_ref(&good), Some(&grant)).is_ok());
        assert!(check_pieces(&inputs, std::slice::from_ref(&good), None).is_err(), "no read grant");
        let mut elsewhere = good.clone();
        elsewhere.pieces[0].key = "uploads/other/pieces/a/00001".to_owned();
        assert!(check_pieces(&inputs, &[elsewhere], Some(&grant)).is_err());
        let mut beyond = good.clone();
        beyond.pieces[0].number = 3;
        assert!(check_pieces(&inputs, &[beyond], Some(&grant)).is_err());
        assert!(check_pieces(&[input("data", "train.jsonl", 20)], &[good], Some(&grant)).is_err(), "kept whole");
    }

    #[tokio::test(start_paused = true)]
    async fn every_input_is_downloaded_into_its_slot_with_its_folders_kept() {
        let objects = Objects::default();
        for (name, body) in
            [("config.json", &b"{}"[..]), ("weights/model-00001.safetensors", b"abcd"), ("train.jsonl", b"{\"x\":1}\n")]
        {
            objects.lock().unwrap().insert(format!("{UPLOAD}{name}"), body.to_vec());
        }
        let folder = tempfile::tempdir().unwrap();
        let inputs = [
            input("model", "config.json", 2),
            input("model", "weights/model-00001.safetensors", 4),
            input("model", "empty/__init__.py", 0),
            input("data", "train.jsonl", 8),
        ];

        let staged =
            stage(store(&objects), &inputs, &Arrivals::default(), folder.path(), &LogWriter::discard()).await.unwrap();

        assert_eq!(staged["model"], folder.path().join("input/model"));
        assert_eq!(staged["data"], folder.path().join("input/data"));
        assert_eq!(std::fs::read(folder.path().join("input/model/weights/model-00001.safetensors")).unwrap(), b"abcd");
        assert_eq!(std::fs::read(folder.path().join("input/model/empty/__init__.py")).unwrap(), b"");
        assert_eq!(std::fs::read(folder.path().join("input/data/train.jsonl")).unwrap(), b"{\"x\":1}\n");
    }

    #[tokio::test(start_paused = true)]
    async fn a_missing_object_fails_the_attempt() {
        let objects = Objects::default();
        let folder = tempfile::tempdir().unwrap();

        let error = stage_one(&objects, input("data", "train.jsonl", 8), folder.path()).await;

        assert!(error.unwrap_err().to_string().contains("doesn't exist"));
        assert!(!folder.path().join("input/data/train.jsonl").exists());
    }

    #[tokio::test(start_paused = true)]
    async fn the_wrong_size_is_refused() {
        let objects = Objects::default();
        objects.lock().unwrap().insert(format!("{UPLOAD}train.jsonl"), b"short".to_vec());
        let folder = tempfile::tempdir().unwrap();

        let error = stage_one(&objects, input("data", "train.jsonl", 8), folder.path()).await;

        assert_eq!(error.unwrap_err().to_string(), "data/train.jsonl is 5 bytes, not the 8 expected");
    }

    #[tokio::test(start_paused = true)]
    async fn a_folder_of_many_files_arrives_whole() {
        let objects = Objects::default();
        let inputs: Vec<InputRef> = (1..=25)
            .map(|i| {
                let name = format!("shards/part-{i:03}.bin");
                objects.lock().unwrap().insert(format!("{UPLOAD}{name}"), vec![u8::try_from(i).unwrap(); i]);
                input("model", &name, i64::try_from(i).unwrap())
            })
            .collect();
        let folder = tempfile::tempdir().unwrap();

        stage(store(&objects), &inputs, &Arrivals::default(), folder.path(), &LogWriter::discard()).await.unwrap();

        let staged = std::fs::read_dir(folder.path().join("input/model/shards")).unwrap().count();
        assert_eq!(staged, 25);
        assert_eq!(std::fs::read(folder.path().join("input/model/shards/part-025.bin")).unwrap(), vec![25; 25]);
    }

    #[test]
    fn every_input_must_be_inside_the_read_grant() {
        let objects = Objects::default();
        let grant = MemoryStore::new(&objects, &[UPLOAD], false).grant();
        let elsewhere = InputRef {
            prefix: "uploads/0190f3a2-0000-7000-8000-00000000000b/files/".to_owned(),
            ..input("data", "a", 1)
        };

        assert!(check_covered(&[input("model", "a", 1)], Some(&grant)).is_ok());
        assert!(check_covered(&[input("model", "a", 1), elsewhere], Some(&grant)).is_err());
        assert!(check_covered(&[input("model", "a", 1)], None).is_err(), "no read grant");
        assert!(check_covered(&[], None).is_ok(), "nothing to stage");
    }

    #[test]
    fn only_safe_slots_paths_and_whole_prefixes_pass() {
        assert!(check(&[input("model", "a/b/config.json", 1), input("data", "a", 0)]).is_ok());
        for bad in [
            input("model", "../etc/passwd", 1),
            input("model", "a/../b", 1),
            input("model", "/etc/passwd", 1),
            input("model", "a//b", 1),
            input("model", "a b", 1),
            input("Model", "a", 1),
            input("", "a", 1),
            input("model", "a", -1),
            InputRef { prefix: "uploads/x".to_owned(), ..input("model", "a", 1) },
        ] {
            assert!(check(std::slice::from_ref(&bad)).is_err(), "{bad:?}");
        }
        assert!(check(&[input("model", "a", 1), input("model", "a", 1)]).is_err(), "twice");
        assert!(check(&[input("model", "a", 1), input("model", "a/b", 1)]).is_err(), "a file and a folder");
        assert!(check(&[input("model", "a", 1), input("data", "a/b", 1)]).is_ok(), "different slots");
    }
}
