//! A folder of files, or one file, uploaded straight to storage (ADR 0019, ADR 0022), as home internet allows: the
//! same as the web app's upload (web/src/features/book/upload.ts), in Rust.
//!
//! - `POST /v1/uploads` opens it with each file's path and size, asking to send it in pieces (ADR 0104);
//! - links are signed on demand (`POST /v1/uploads/{id}/piece-urls`), a hundred at a time, so 2,560 pieces never ask
//!   for 2,560 links at once; each piece is a slice of its file, never the whole file in memory, PUT three at a time;
//! - each piece is then recorded with its length and SHA-256 (`POST /v1/uploads/{id}/pieces`), a few seconds' worth to
//!   a call, and the upload is ready once every piece is. The server remembers which it has, so running the same command
//!   again opens the same upload with the same Idempotency-Key and sends only the rest;
//! - an upload opened before pieces is sent in parts instead, as it always was: each `ETag` is remembered in a file as
//!   it arrives (`src/resume.rs`), and every file completed at the end (`POST /v1/uploads/{id}/complete`);
//! - the record outlives the upload: it is kept until the booking that uses it has been answered (`run` forgets it
//!   then), so a re-run after a lost answer opens the same, ready upload and books with the same upload id;
//! - a failed send is retried three times with backoff; an expired link (403) gets a fresh one.

use std::collections::BTreeMap;
use std::io::SeekFrom;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, PoisonError};
use std::time::{Duration, Instant};

use futures_util::stream::{self, StreamExt};
use reqwest::Method;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncSeekExt};
use uuid::Uuid;

use crate::api::{
    CompleteUploadRequest, CompletedFile, CompletedFilePath, CreateUploadRequest, CreateUploadRequestLayout,
    PartLinksRequest, PieceLinkRequest, PieceLinksRequest, RecordPiecesRequest, RecordedPieces, SentPiece,
    SentPieceEncoding, UploadDetail, UploadFileRequest, UploadPartLinks, UploadPieceLinks, UploadResponseStatus,
    UploadedPart, UploadedPartEtag,
};
use crate::bytes_fmt::format_bytes;
use crate::client::Client;
use crate::context::Context;
use crate::error::{CliError, Result};
use crate::files::{self, Local, fingerprint, part_range};
use crate::hex::hex;
use crate::resume::{ResumeStore, Unfinished};

const CONCURRENCY: usize = 3;
/// The most part links, and the most files to complete, one request takes, as the API allows.
const PER_REQUEST: usize = 100;
const RETRIES: u32 = 3;
/// How long sent pieces wait to be recorded together, so a long upload stays well inside the API's request limit.
const RECORD_EVERY: Duration = Duration::from_secs(5);
/// The longest wait the API's request limit may ask for that an upload sits out.
const MOST_WAIT: u64 = 60;

/// An upload that is ready, and the fingerprint its record is kept under until the booking that uses it is answered.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Uploaded {
    pub id: Uuid,
    pub fingerprint: String,
}

/// Uploads what's at `root`, or carries on with it; the upload once it's ready. Its record stays in `resume` until
/// the caller forgets it.
///
/// # Errors
/// If the files can't be read, the API refuses, or a part fails for good.
pub async fn upload(ctx: &Context, resume: &ResumeStore, root: &std::path::Path, label: &str) -> Result<Uploaded> {
    let (name, files) = files::collect(root)?;
    let fp = fingerprint(&name, &files);
    let total: u64 = files.iter().map(|file| file.size).sum();
    let specs = CreateUploadRequest {
        name: name
            .as_str()
            .try_into()
            .map_err(|_| CliError::usage(format!("{} has a name the API can't take", root.display())))?,
        files: files
            .iter()
            .map(|file| {
                Ok(UploadFileRequest {
                    path: file.path.as_str().try_into().map_err(|_| {
                        CliError::usage(format!("{} can't be uploaded: its path is empty or too long", file.path))
                    })?,
                    size_bytes: i64::try_from(file.size).map_err(|_| CliError::usage("a file is too large"))?,
                })
            })
            .collect::<Result<_>>()?,
        purpose: None,
        layout: Some(CreateUploadRequestLayout::Pieces),
    };
    ctx.note(format!("{label}: {} file(s), {}", files.len(), format_bytes(total)));
    let (opened, mut record) = open(ctx, resume, &fp, &specs).await?;
    let id = opened.upload.id;
    record.upload_id = Some(id);
    if opened.upload.status == UploadResponseStatus::Ready {
        ctx.note(format!("{label}: already uploaded"));
        return Ok(Uploaded { id, fingerprint: fp });
    }
    let by_path: BTreeMap<&str, &Local> = files.iter().map(|file| (file.path.as_str(), file)).collect();
    let going = Going { ctx, id, by_path, label, total };
    match opened.upload.piece_size_bytes {
        Some(size) => {
            let size = u64::try_from(size)
                .map_err(|_| CliError::failed("the API sent a piece size this version can't use"))?;
            send_pieces(&going, &opened, size).await?;
        }
        None => send_parts(&going, &opened, resume, &fp, record).await?,
    }
    ctx.note(format!("{label}: uploaded {}", format_bytes(total)));
    Ok(Uploaded { id, fingerprint: fp })
}

/// What every send of one upload needs.
struct Going<'a> {
    ctx: &'a Context,
    id: Uuid,
    by_path: BTreeMap<&'a str, &'a Local>,
    label: &'a str,
    total: u64,
}

/// A piece still to send: its file, its number and its length.
type Piece = (String, u32, u64);

/// Every piece storage doesn't have yet, sent and recorded.
async fn send_pieces(going: &Going<'_>, opened: &UploadDetail, piece_size: u64) -> Result<()> {
    let mut todo: Vec<Piece> = Vec::new();
    let mut base = 0_u64;
    for file in &opened.files {
        let size = u64::try_from(file.size_bytes).unwrap_or(0);
        for number in 1..=u32::try_from(file.piece_count).unwrap_or(0) {
            let (from, to) = part_range(number, piece_size, size);
            if i32::try_from(number).is_ok_and(|number| file.arrived_pieces.contains(&number)) {
                base += to - from;
            } else {
                todo.push((file.path.clone(), number, to - from));
            }
        }
    }
    let progress = Progress::new(base, going.total);
    let links = PieceLinks::default();
    let recorder = Recorder::new();
    let (links, recorder, progress, todo_ref) = (&links, &recorder, &progress, &todo);
    let sent = stream::iter(todo.clone()).map(|(path, number, length)| async move {
        let file = going.by_path[path.as_str()];
        let slice = Slice { file, number, size: piece_size, what: "piece" };
        let link = async || links.url(&going.ctx.client, going.id, &path, number, todo_ref).await;
        let forget = async || links.forget(&path, number).await;
        let delivered = deliver(going, &slice, true, link, forget, progress).await?;
        let piece = sent_piece(&path, number, length, &delivered.sha256)?;
        recorder.add(&going.ctx.client, going.id, piece).await
    });
    let mut running = sent.buffer_unordered(CONCURRENCY);
    while let Some(done) = running.next().await {
        done?;
    }
    recorder.flush(&going.ctx.client, going.id).await
}

fn sent_piece(path: &str, number: u32, length: u64, sha256: &str) -> Result<SentPiece> {
    let unfit = || CliError::failed("a piece the API can't take");
    Ok(SentPiece {
        path: path.try_into().map_err(|_| unfit())?,
        number: std::num::NonZeroU32::new(number).ok_or_else(unfit)?,
        original_bytes: std::num::NonZeroU64::new(length).ok_or_else(unfit)?,
        stored_bytes: std::num::NonZeroU64::new(length).ok_or_else(unfit)?,
        sha256: sha256.try_into().map_err(|_| unfit())?,
        encoding: SentPieceEncoding::Plain,
    })
}

/// Sent pieces, recorded with the API: the first at once, so an upload cut off early keeps what it sent, then a few
/// seconds' worth at a time.
struct Recorder(tokio::sync::Mutex<(Vec<SentPiece>, Option<Instant>)>);

impl Recorder {
    fn new() -> Self {
        Self(tokio::sync::Mutex::new((Vec::new(), None)))
    }

    async fn add(&self, client: &Client, id: Uuid, piece: SentPiece) -> Result<()> {
        let mut waiting = self.0.lock().await;
        waiting.0.push(piece);
        if waiting.0.len() >= PER_REQUEST || waiting.1.is_none_or(|last| last.elapsed() >= RECORD_EVERY) {
            record(client, id, &mut waiting).await?;
        }
        Ok(())
    }

    async fn flush(&self, client: &Client, id: Uuid) -> Result<()> {
        record(client, id, &mut *self.0.lock().await).await
    }
}

async fn record(client: &Client, id: Uuid, waiting: &mut (Vec<SentPiece>, Option<Instant>)) -> Result<()> {
    waiting.1 = Some(Instant::now());
    while !waiting.0.is_empty() {
        let count = waiting.0.len().min(PER_REQUEST);
        let body = RecordPiecesRequest { pieces: waiting.0[..count].to_vec() };
        let path = format!("/v1/uploads/{id}/pieces");
        patiently(async || client.post::<_, RecordedPieces>(&path, &body, None).await).await?;
        waiting.0.drain(..count);
    }
    Ok(())
}

/// What `call` answers, waiting out the API's request limit a few times.
async fn patiently<T>(call: impl AsyncFn() -> Result<T>) -> Result<T> {
    for _ in 0..RETRIES {
        match call().await {
            Err(error) if error.problem.as_deref() == Some("rate-limited") => match error.retry_after {
                Some(seconds) if seconds <= MOST_WAIT => tokio::time::sleep(Duration::from_secs(seconds)).await,
                _ => return Err(error),
            },
            answer => return answer,
        }
    }
    call().await
}

/// Every part the record doesn't have, sent, and every unfinished file completed.
async fn send_parts(
    going: &Going<'_>,
    opened: &UploadDetail,
    resume: &ResumeStore,
    fp: &str,
    mut record: Unfinished,
) -> Result<()> {
    let part_size = u64::try_from(opened.upload.part_size_bytes)
        .map_err(|_| CliError::failed("the API sent a part size this version can't use"))?;

    // What storage still needs: every part of every unfinished file that the record doesn't have.
    let mut todo: Vec<(String, u32)> = Vec::new();
    let mut base = 0_u64;
    let mut left = Vec::new();
    for file in &opened.files {
        if file.done {
            base += u64::try_from(file.size_bytes).unwrap_or(0);
            continue;
        }
        left.push(file.path.clone());
        let taken = record.parts.entry(file.path.clone()).or_default();
        for number in 1..=u32::try_from(file.part_count).unwrap_or(0) {
            if taken.contains_key(&number) {
                let size = u64::try_from(file.size_bytes).unwrap_or(0);
                let (from, to) = part_range(number, part_size, size);
                base += to - from;
            } else {
                todo.push((file.path.clone(), number));
            }
        }
    }
    let state = Mutex::new(record);
    let progress = Progress::new(base, going.total);
    let links = Links::default();
    let (state_ref, links, progress, todo_ref) = (&state, &links, &progress, &todo);
    let sent = stream::iter(todo.clone()).map(|(path, number)| async move {
        let file = going.by_path[path.as_str()];
        let slice = Slice { file, number, size: part_size, what: "part" };
        let link = async || links.url(&going.ctx.client, going.id, &path, number, todo_ref).await;
        let forget = async || links.forget(&path, number).await;
        let delivered = deliver(going, &slice, false, link, forget, progress).await?;
        let etag = delivered.etag.ok_or_else(|| CliError::network("storage didn't say it had the part (no ETag)"))?;
        let mut record = state_ref.lock().unwrap_or_else(PoisonError::into_inner);
        record.parts.entry(path).or_default().insert(number, etag);
        resume.write(fp, &record);
        Ok::<(), CliError>(())
    });
    let mut running = sent.buffer_unordered(CONCURRENCY);
    while let Some(done) = running.next().await {
        done?;
    }
    drop(running);

    let record = state.lock().unwrap_or_else(PoisonError::into_inner).clone();
    complete(&going.ctx.client, going.id, &left, &record).await
}

/// The upload these files went to before, if one is remembered and still wanted, opened again with its key; else a
/// new one.
async fn open(
    ctx: &Context,
    resume: &ResumeStore,
    fp: &str,
    specs: &CreateUploadRequest,
) -> Result<(UploadDetail, Unfinished)> {
    if let Some(saved) = resume.read(fp) {
        match ctx.client.post::<_, UploadDetail>("/v1/uploads", specs, Some(&saved.key)).await {
            Ok(again)
                if Some(again.upload.id) == saved.upload_id
                    && matches!(again.upload.status, UploadResponseStatus::Pending | UploadResponseStatus::Ready) =>
            {
                ctx.note("carrying on from where it stopped");
                return Ok((again, saved));
            }
            // Gone, failed or refused: start over.
            Ok(_) | Err(_) => resume.forget(fp),
        }
    }
    let key = Uuid::now_v7().to_string();
    let opened: UploadDetail = ctx.client.post("/v1/uploads", specs, Some(&key)).await?;
    let record = Unfinished { upload_id: Some(opened.upload.id), key, parts: BTreeMap::new() };
    resume.write(fp, &record);
    Ok((opened, record))
}

/// Part links already asked for, by file path and part number.
#[derive(Clone, Default)]
struct Links(Arc<tokio::sync::Mutex<BTreeMap<(String, u32), String>>>);

impl Links {
    /// The link for one part, asking for it and the file's next parts still to send, a hundred at most.
    async fn url(&self, client: &Client, id: Uuid, path: &str, number: u32, todo: &[(String, u32)]) -> Result<String> {
        let mut known = self.0.lock().await;
        if let Some(url) = known.get(&(path.to_owned(), number)) {
            return Ok(url.clone());
        }
        let mut wanted: Vec<u32> = vec![number];
        wanted.extend(
            todo.iter()
                .filter(|(p, n)| p == path && *n != number && !known.contains_key(&(p.clone(), *n)))
                .map(|(_, n)| *n),
        );
        wanted.truncate(PER_REQUEST);
        let body = PartLinksRequest {
            path: path.try_into().map_err(|_| CliError::failed("a file path the API can't take"))?,
            part_numbers: wanted.iter().filter_map(|n| std::num::NonZeroU32::new(*n)).collect(),
        };
        let links: UploadPartLinks = client.post(&format!("/v1/uploads/{id}/part-urls"), &body, None).await?;
        for link in links.parts {
            known.insert((path.to_owned(), u32::try_from(link.number).unwrap_or(0)), link.url);
        }
        known
            .get(&(path.to_owned(), number))
            .cloned()
            .ok_or_else(|| CliError::failed(format!("the API sent no link for part {number} of {path}")))
    }

    async fn forget(&self, path: &str, number: u32) {
        self.0.lock().await.remove(&(path.to_owned(), number));
    }
}

/// Piece links already asked for, by file path and piece number.
#[derive(Default)]
struct PieceLinks(tokio::sync::Mutex<BTreeMap<(String, u32), String>>);

impl PieceLinks {
    /// The link for one piece, asking for it and the next still to send, a hundred at most.
    async fn url(&self, client: &Client, id: Uuid, path: &str, number: u32, todo: &[Piece]) -> Result<String> {
        let mut known = self.0.lock().await;
        let asked = (path.to_owned(), number);
        if let Some(url) = known.get(&asked) {
            return Ok(url.clone());
        }
        let unfit = || CliError::failed("a piece the API can't take");
        let pieces = todo
            .iter()
            .skip_while(|(p, n, _)| (p.as_str(), *n) != (path, number))
            .filter(|(p, n, _)| !known.contains_key(&(p.clone(), *n)))
            .take(PER_REQUEST)
            .map(|(path, number, length)| {
                Ok(PieceLinkRequest {
                    path: path.as_str().try_into().map_err(|_| unfit())?,
                    number: std::num::NonZeroU32::new(*number).ok_or_else(unfit)?,
                    stored_bytes: std::num::NonZeroU64::new(*length).ok_or_else(unfit)?,
                })
            })
            .collect::<Result<_>>()?;
        let body = PieceLinksRequest { pieces };
        let at = format!("/v1/uploads/{id}/piece-urls");
        let links = patiently(async || client.post::<_, UploadPieceLinks>(&at, &body, None).await).await?;
        for link in links.pieces {
            known.insert((link.path, u32::try_from(link.number).unwrap_or(0)), link.url);
        }
        known
            .get(&asked)
            .cloned()
            .ok_or_else(|| CliError::failed(format!("the API sent no link for piece {number} of {path}")))
    }

    async fn forget(&self, path: &str, number: u32) {
        self.0.lock().await.remove(&(path.to_owned(), number));
    }
}

/// A part or a piece of a file: number `number` of those `size` long.
struct Slice<'a> {
    file: &'a Local,
    number: u32,
    size: u64,
    what: &'static str,
}

/// What came of sending a slice: storage's `ETag`, and the SHA-256 of what was sent, when asked for.
struct Delivered {
    etag: Option<String>,
    sha256: String,
}

/// Sends one slice of a file to its link, which `link` asks for and `forget` drops once it has expired.
async fn deliver(
    going: &Going<'_>,
    slice: &Slice<'_>,
    hashed: bool,
    link: impl AsyncFn() -> Result<String>,
    forget: impl AsyncFn(),
    progress: &Progress,
) -> Result<Delivered> {
    let (from, to) = part_range(slice.number, slice.size, slice.file.size);
    let mut failures = 0;
    let mut refreshes = 0;
    loop {
        let url = link().await?;
        let body = read_slice(&slice.file.from, from, to - from).await?;
        let sha256 = if hashed { hex(&Sha256::digest(&body)) } else { String::new() };
        match put(going.ctx.client.transfers(), &url, body).await {
            Ok(etag) => {
                progress.add(to - from, going.ctx, going.label);
                return Ok(Delivered { etag, sha256 });
            }
            Err(Failure::Status(403)) if refreshes < RETRIES => {
                // The link has expired: forget it, so the next try asks for a fresh one.
                refreshes += 1;
                forget().await;
            }
            Err(failure) => {
                failures += 1;
                if failures > RETRIES {
                    return Err(CliError::network(format!(
                        "{} {} of {} couldn't be sent: {failure}",
                        slice.what, slice.number, slice.file.path
                    )));
                }
                tokio::time::sleep(Duration::from_secs(2_u64.pow(failures - 1))).await;
            }
        }
    }
}

async fn read_slice(path: &PathBuf, from: u64, len: u64) -> Result<Vec<u8>> {
    let fail = |e: std::io::Error| CliError::failed(format!("couldn't read {}: {e}", path.display()));
    let mut file = tokio::fs::File::open(path).await.map_err(fail)?;
    file.seek(SeekFrom::Start(from)).await.map_err(fail)?;
    let mut bytes =
        vec![0; usize::try_from(len).map_err(|_| CliError::failed("a part is too large for this computer"))?];
    file.read_exact(&mut bytes).await.map_err(fail)?;
    Ok(bytes)
}

enum Failure {
    Status(u16),
    Other(String),
}

impl std::fmt::Display for Failure {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Status(status) => write!(f, "storage answered {status}"),
            Self::Other(why) => f.write_str(why),
        }
    }
}

/// A network error with everything underneath it ("error sending request: connection reset by peer"), and without the
/// signed link, which carries the grant's signature and has no business in a message.
fn describe(error: reqwest::Error) -> String {
    let error = error.without_url();
    let mut text = error.to_string();
    let mut source = std::error::Error::source(&error);
    while let Some(cause) = source {
        text.push_str(": ");
        text.push_str(&cause.to_string());
        source = cause.source();
    }
    text
}

/// One slice to its signed link; storage's answer carries its `ETag`.
async fn put(http: &reqwest::Client, url: &str, body: Vec<u8>) -> std::result::Result<Option<String>, Failure> {
    let response = http.put(url).body(body).send().await.map_err(|e| Failure::Other(describe(e)))?;
    if !response.status().is_success() {
        return Err(Failure::Status(response.status().as_u16()));
    }
    Ok(response.headers().get(reqwest::header::ETAG).and_then(|value| value.to_str().ok()).map(str::to_owned))
}

async fn complete(client: &Client, id: Uuid, left: &[String], record: &Unfinished) -> Result<()> {
    let finished: Vec<CompletedFile> = left
        .iter()
        .map(|path| {
            Ok(CompletedFile {
                path: CompletedFilePath::try_from(path.as_str())
                    .map_err(|_| CliError::failed("a file path the API can't take"))?,
                parts: record
                    .parts
                    .get(path)
                    .into_iter()
                    .flatten()
                    .map(|(number, etag)| {
                        Ok(UploadedPart {
                            number: std::num::NonZeroU32::new(*number)
                                .ok_or_else(|| CliError::failed("a part number of 0"))?,
                            etag: UploadedPartEtag::try_from(etag.as_str())
                                .map_err(|_| CliError::failed("an ETag the API can't take"))?,
                        })
                    })
                    .collect::<Result<_>>()?,
            })
        })
        .collect::<Result<_>>()?;
    for batch in finished.chunks(PER_REQUEST) {
        let body = CompleteUploadRequest { files: batch.to_vec() };
        client.send(client.authed(Method::POST, &format!("/v1/uploads/{id}/complete"))?.json(&body)).await?;
    }
    Ok(())
}

/// Bytes storage has taken, shown as a percentage and a speed about once a second.
struct Progress {
    total: u64,
    inner: Mutex<(u64, Instant, Instant, u64)>,
}

impl Progress {
    fn new(base: u64, total: u64) -> Self {
        let now = Instant::now();
        Self { total, inner: Mutex::new((base, now, now, base)) }
    }

    fn add(&self, bytes: u64, ctx: &Context, label: &str) {
        let mut inner = self.inner.lock().unwrap_or_else(PoisonError::into_inner);
        inner.0 += bytes;
        let (sent, started, last, base) = *inner;
        if last.elapsed() >= Duration::from_secs(1) || sent >= self.total {
            inner.1 = started;
            inner.2 = Instant::now();
            let speed =
                u64::try_from(u128::from(sent - base) * 1000 / started.elapsed().as_millis().max(1)).unwrap_or(0);
            let percent = sent.saturating_mul(100).checked_div(self.total).unwrap_or(100);
            ctx.note(format!(
                "{label}: {percent}%  {} of {}  {}/s",
                format_bytes(sent),
                format_bytes(self.total),
                format_bytes(speed)
            ));
        }
    }
}
