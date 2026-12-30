//! Downloading one object (ADR 0097): in ranges of [`RANGE_BYTES`], [`IN_FLIGHT`] at once across every download of a
//! store, so of an attempt, each written at its own place in a file beside the real one, which gets its name only when
//! it's whole. No request has a time limit as a whole, so a slow line isn't a broken one: a request is dropped when
//! nothing comes from it for [`SILENCE`], what it hadn't brought is asked for again, and a download is given up only when
//! nothing at all has arrived for [`GIVE_UP_AFTER`]. Every request is signed as it's made, from the grant as it is then,
//! so a download longer than a grant carries on with the next one.

use std::io::SeekFrom;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use reqwest::header::{CONTENT_RANGE, ETAG, HeaderValue, IF_MATCH, RANGE};
use reqwest::{Response, StatusCode};
use rusty_s3::actions::S3Action;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncSeekExt, AsyncWrite, AsyncWriteExt};
use tokio::sync::{OwnedSemaphorePermit, Semaphore};
use tokio::task::JoinSet;
use tokio::time::Instant;

use super::{Requests, SIGNED_FOR, StorageError, describe, hex};

/// What one request asks for. A connection that's cut costs at most this much.
pub const RANGE_BYTES: u64 = 16 * 1024 * 1024;
/// How many ranges a store asks for at once, over all its downloads: one connection alone rarely fills a home line.
pub const IN_FLIGHT: usize = 4;
/// How long a request may bring nothing before it's dropped and asked again.
pub const SILENCE: Duration = Duration::from_secs(30);
/// How long nothing at all may arrive, on any request, before a download is given up.
pub const GIVE_UP_AFTER: Duration = Duration::from_mins(5);
/// The pause before a range is asked for again grows with the tries that brought nothing, up to this many times over.
const LONGEST_PAUSE: u32 = 15;

/// How a store's downloads behave, and what they have brought so far.
#[derive(Clone)]
pub(super) struct Downloads {
    pub range_bytes: u64,
    pub silence: Duration,
    pub give_up: Duration,
    permits: Arc<Semaphore>,
    arrived: Arc<AtomicU64>,
    /// When bytes last arrived, on any request.
    last_arrival: Arc<Mutex<Instant>>,
}

impl Downloads {
    pub fn new() -> Self {
        Self {
            range_bytes: RANGE_BYTES,
            silence: SILENCE,
            give_up: GIVE_UP_AFTER,
            permits: Arc::new(Semaphore::new(IN_FLIGHT)),
            arrived: Arc::new(AtomicU64::new(0)),
            last_arrival: Arc::new(Mutex::new(Instant::now())),
        }
    }

    pub fn arrived(&self) -> u64 {
        self.arrived.load(Ordering::Relaxed)
    }

    fn count(&self, bytes: u64) {
        self.arrived.fetch_add(bytes, Ordering::Relaxed);
        *self.last_arrival.lock().unwrap_or_else(PoisonError::into_inner) = Instant::now();
    }

    /// The right to have one request under way. The semaphore is never closed, so there is always one in the end.
    async fn permit(&self) -> Option<OwnedSemaphorePermit> {
        Arc::clone(&self.permits).acquire_owned().await.ok()
    }
}

/// Why a request didn't bring all it was asked for.
enum Short {
    /// Worth asking again: the line dropped or went quiet, or storage had a bad moment.
    Again(String),
    /// Asking again can't help.
    Final(StorageError),
}

/// The object as the first answer described it, which every later one must agree with.
#[derive(Clone)]
struct Object {
    size: u64,
    etag: HeaderValue,
}

/// One download's requests.
#[derive(Clone)]
struct Fetch {
    requests: Requests,
    downloads: Downloads,
    key: Arc<str>,
    /// The file being written, beside the one asked for.
    part: Arc<Path>,
    began: Instant,
    pause: Duration,
}

/// Downloads `key` into `path`, returning its size. `path` doesn't exist until the object is whole.
pub(super) async fn download(
    requests: Requests,
    downloads: Downloads,
    key: &str,
    path: &Path,
    pause: Duration,
) -> Result<u64, StorageError> {
    let part: Arc<Path> = beside(path).into();
    let fetch = Fetch { requests, downloads, key: key.into(), part: Arc::clone(&part), began: Instant::now(), pause };
    let result = fetch.whole().await;
    match result {
        Ok(size) => {
            tokio::fs::rename(&part, path).await.map_err(local)?;
            Ok(size)
        }
        Err(error) => {
            let _ = tokio::fs::remove_file(&part).await;
            Err(error)
        }
    }
}

/// The object at `key`, read into memory with the same patience as a download, for a piece of a file (ADR 0104): `None`
/// for an object that isn't exactly `length` bytes.
pub(super) async fn piece(
    requests: Requests,
    downloads: Downloads,
    key: &str,
    length: u64,
    pause: Duration,
) -> Result<Option<Vec<u8>>, StorageError> {
    let unused: Arc<Path> = PathBuf::new().into();
    let fetch = Fetch { requests, downloads, key: key.into(), part: unused, began: Instant::now(), pause };
    let Some(end) = length.checked_sub(1) else { return Ok(None) };
    let mut body = Vec::with_capacity(usize::try_from(length).unwrap_or(0));
    let (mut at, mut tries, mut object) = (0, 0, None);
    while at <= end {
        let permit = fetch.downloads.permit().await;
        let (response, described) = match fetch.ask(at, end, object.as_ref()).await {
            Ok(Some(answer)) => answer,
            Ok(None) => return Ok(None),
            Err(Short::Final(error)) => return Err(error),
            Err(Short::Again(why)) => {
                drop(permit);
                fetch.pause_or_give_up(&why, &mut tries).await?;
                continue;
            }
        };
        if described.size != length {
            return Ok(None);
        }
        object = Some(described);
        let before = at;
        let outcome = fetch.receive(response, &mut body, &mut at, end).await;
        drop(permit);
        if at > before {
            tries = 0;
        }
        match outcome {
            Ok(()) => {}
            Err(Short::Final(error)) => return Err(error),
            Err(Short::Again(why)) => fetch.pause_or_give_up(&why, &mut tries).await?,
        }
    }
    Ok(Some(body))
}

/// Where a download is written until it's whole: in the same folder, under a name no object's file can have (`~` is in no
/// path the control plane stores), and short, so a long name doesn't make one the filesystem refuses.
fn beside(path: &Path) -> PathBuf {
    let name = path.file_name().unwrap_or_default().as_encoded_bytes();
    path.with_file_name(format!("~{}.part", &hex(&Sha256::digest(name))[..16]))
}

#[allow(clippy::needless_pass_by_value)] // What `map_err` hands over.
fn local(error: std::io::Error) -> StorageError {
    StorageError::Failed(format!("writing the download failed: {error}"))
}

impl Fetch {
    /// Every range, a few at a time. The ranges are tasks of one set, so dropping this download ends them all.
    async fn whole(&self) -> Result<u64, StorageError> {
        let mut tries = 0;
        let (object, first) = loop {
            let permit = self.downloads.permit().await;
            match self.ask(0, self.downloads.range_bytes - 1, None).await {
                Ok(Some((response, object))) => break (object, Some((response, permit))),
                // Only an empty object has no first byte to give.
                Ok(None) => {
                    tokio::fs::File::create(&self.part).await.map_err(local)?;
                    return Ok(0);
                }
                Err(Short::Final(error)) => return Err(error),
                Err(Short::Again(why)) => {
                    drop(permit);
                    self.pause_or_give_up(&why, &mut tries).await?;
                }
            }
        };
        tokio::fs::File::create(&self.part).await.map_err(local)?;
        let (size, step) = (object.size, self.downloads.range_bytes);
        let mut ranges = JoinSet::new();
        ranges.spawn(self.clone().range(0, step.min(size) - 1, object.clone(), first));
        let mut next = step;
        loop {
            while ranges.len() < IN_FLIGHT && next < size {
                let end = size.min(next + step) - 1;
                ranges.spawn(self.clone().range(next, end, object.clone(), None));
                next += step;
            }
            let failed = match ranges.join_next().await {
                None => return Ok(size),
                Some(Ok(Ok(()))) => continue,
                Some(Ok(Err(error))) => error,
                Some(Err(error)) => StorageError::Failed(format!("a part of the download stopped: {error}")),
            };
            ranges.shutdown().await;
            return Err(failed);
        }
    }

    /// Bytes `start..=end` of the object, written at their place in the file. A request that brings only some of them is
    /// followed by one for the rest.
    async fn range(
        self,
        start: u64,
        end: u64,
        object: Object,
        mut first: Option<(Response, Option<OwnedSemaphorePermit>)>,
    ) -> Result<(), StorageError> {
        let mut file = tokio::fs::OpenOptions::new().write(true).open(&self.part).await.map_err(local)?;
        file.seek(SeekFrom::Start(start)).await.map_err(local)?;
        let mut at = start;
        let mut tries = 0;
        while at <= end {
            let (response, permit) = if let Some(ready) = first.take() {
                ready
            } else {
                let permit = self.downloads.permit().await;
                match self.ask(at, end, Some(&object)).await {
                    Ok(Some((response, _))) => (response, permit),
                    Ok(None) => return Err(replaced()),
                    Err(Short::Final(error)) => return Err(error),
                    Err(Short::Again(why)) => {
                        drop(permit);
                        self.pause_or_give_up(&why, &mut tries).await?;
                        continue;
                    }
                }
            };
            let before = at;
            let outcome = self.receive(response, &mut file, &mut at, end).await;
            drop(permit);
            if at > before {
                tries = 0;
            }
            match outcome {
                Ok(()) => {}
                Err(Short::Final(error)) => return Err(error),
                Err(Short::Again(why)) => self.pause_or_give_up(&why, &mut tries).await?,
            }
        }
        file.flush().await.map_err(local)
    }

    /// Asks for bytes `from..=to`, and takes nothing but exactly them of the object described; `None` for an object
    /// that turns out to be empty.
    async fn ask(&self, from: u64, to: u64, object: Option<&Object>) -> Result<Option<(Response, Object)>, Short> {
        let range = format!("bytes={from}-{to}");
        let request = self.requests.send_any(&self.key, false, None, |signed, at| {
            let action = signed.bucket.get_object(Some(&signed.credentials), &self.key);
            let request = self.requests.http.get(action.sign_with_time(SIGNED_FOR, at)).header(RANGE, &range);
            match object {
                Some(object) => request.header(IF_MATCH, object.etag.clone()),
                None => request,
            }
        });
        let response = match tokio::time::timeout(self.downloads.silence, request).await {
            Err(_) => return Err(Short::Again("storage didn't answer".to_owned())),
            Ok(Err(StorageError::Failed(why))) => return Err(Short::Again(why)),
            Ok(Err(error)) => return Err(Short::Final(error)),
            Ok(Ok(response)) => response,
        };
        let refused = |why: &str| Short::Final(StorageError::Failed(why.to_owned()));
        match response.status() {
            StatusCode::PARTIAL_CONTENT => {}
            StatusCode::OK => return Err(refused("storage answered a request for a part with the whole object")),
            StatusCode::NOT_FOUND => return Err(Short::Final(StorageError::NotFound(self.key.to_string()))),
            // An empty object has no first range to give.
            StatusCode::RANGE_NOT_SATISFIABLE if object.is_none() => {
                return self.empty().await.map(|()| None);
            }
            StatusCode::PRECONDITION_FAILED | StatusCode::RANGE_NOT_SATISFIABLE => {
                return Err(Short::Final(replaced()));
            }
            status => return Err(Short::Again(format!("{status}"))),
        }
        let header = |name| response.headers().get(name);
        let Some((first, last, size)) = header(CONTENT_RANGE).and_then(content_range) else {
            return Err(refused("storage didn't say which part it answered with"));
        };
        let Some(etag) = header(ETAG).cloned() else {
            return Err(refused("storage gave a part without the object's ETag"));
        };
        if object.is_some_and(|object| object.size != size || object.etag != etag) {
            return Err(Short::Final(replaced()));
        }
        if first != from || size == 0 || last != to.min(size - 1) {
            return Err(refused("storage didn't answer with the part asked for"));
        }
        Ok(Some((response, Object { size, etag })))
    }

    /// An object with no first byte must be empty when read whole.
    async fn empty(&self) -> Result<(), Short> {
        let request = self.requests.send_any(&self.key, false, Some(self.downloads.silence), |signed, at| {
            let action = signed.bucket.get_object(Some(&signed.credentials), &self.key);
            self.requests.http.get(action.sign_with_time(SIGNED_FOR, at))
        });
        match request.await {
            Ok(response) if response.status().is_success() && response.content_length() == Some(0) => Ok(()),
            Ok(response) => Err(Short::Again(format!("{} for an empty object", response.status()))),
            Err(StorageError::Failed(why)) => Err(Short::Again(why)),
            Err(error) => Err(Short::Final(error)),
        }
    }

    /// Writes what a request for `..=end` brings, moving `at` past every byte written. An answer that ends cleanly
    /// before `end`, or goes past it, isn't the part asked for; one that breaks off is asked for again from `at`.
    async fn receive<W: AsyncWrite + Unpin + Send>(
        &self,
        mut response: Response,
        file: &mut W,
        at: &mut u64,
        end: u64,
    ) -> Result<(), Short> {
        let wrong = |why: &str| Short::Final(StorageError::Failed(why.to_owned()));
        loop {
            let chunk = match tokio::time::timeout(self.downloads.silence, response.chunk()).await {
                Err(_) => return Err(Short::Again("nothing arrived for a while".to_owned())),
                Ok(Err(error)) => return Err(Short::Again(describe(&error))),
                Ok(Ok(None)) if *at <= end => return Err(wrong("storage answered with less than the part asked for")),
                Ok(Ok(None)) => return Ok(()),
                Ok(Ok(Some(chunk))) => chunk,
            };
            let length = chunk.len() as u64;
            if length > (end + 1).saturating_sub(*at) {
                return Err(wrong("storage answered with more than the part asked for"));
            }
            file.write_all(&chunk).await.map_err(|e| Short::Final(local(e)))?;
            *at += length;
            self.downloads.count(length);
        }
    }

    async fn pause_or_give_up(&self, why: &str, tries: &mut u32) -> Result<(), StorageError> {
        let last = *self.downloads.last_arrival.lock().unwrap_or_else(PoisonError::into_inner);
        if last.max(self.began).elapsed() >= self.downloads.give_up {
            return Err(StorageError::Failed(format!("nothing arrived for too long: {why}")));
        }
        *tries = tries.saturating_add(1);
        tracing::warn!(tries, reason = %why, "a part of a download didn't arrive; asking again");
        tokio::time::sleep(self.pause * (*tries).min(LONGEST_PAUSE)).await;
        Ok(())
    }
}

fn replaced() -> StorageError {
    StorageError::Failed("the object was replaced while it was being downloaded".to_owned())
}

/// `bytes first-last/size`.
fn content_range(value: &HeaderValue) -> Option<(u64, u64, u64)> {
    let (range, size) = value.to_str().ok()?.strip_prefix("bytes ")?.split_once('/')?;
    let (first, last) = range.split_once('-')?;
    Some((first.parse().ok()?, last.parse().ok()?, size.parse().ok()?))
}

#[cfg(test)]
mod tests {
    use agent_proto::v1::{StorageGrant, StoragePermission};

    use super::*;
    use crate::fakes3::{FakeS3, Wrong};
    use crate::lease_clock::{FakeLeaseClock, LeaseClock};
    use crate::storage::{Grant, ObjectStore, S3Store, http_client};

    const PREFIX: &str = "uploads/0190f3a2-0000-7000-8000-00000000000a/files/";
    /// Small enough that a test's object has several.
    const RANGE: u64 = 100_000;
    const SILENCE: Duration = Duration::from_millis(500);
    const GIVE_UP: Duration = Duration::from_secs(2);

    fn key() -> String {
        format!("{PREFIX}model.safetensors")
    }

    fn grant(endpoint: &str, token: &str, seconds: i64, at: Duration) -> Grant {
        let message = StorageGrant {
            endpoint: endpoint.to_owned(),
            bucket: "idleo-test".to_owned(),
            access_key_id: "TESTACCESSKEY".to_owned(),
            secret_access_key: "test-secret".to_owned(),
            session_token: token.to_owned(),
            prefixes: vec![PREFIX.to_owned()],
            permission: StoragePermission::ReadOnly.into(),
            expires_in: Some(prost_types::Duration { seconds, nanos: 0 }),
        };
        Grant::from_message(&message, at).unwrap()
    }

    /// A server holding one object of `size` bytes, a store that reads it in small ranges, and an empty folder.
    async fn holding(size: usize) -> (FakeS3, S3Store, Vec<u8>, tempfile::TempDir) {
        let server = FakeS3::start().await;
        let bytes: Vec<u8> = (0..size).map(|i| u8::try_from((i * 31 + i / 251) % 256).unwrap()).collect();
        server.state.lock().unwrap().objects.insert(key(), bytes.clone());
        let clock = Arc::new(FakeLeaseClock::default());
        let store =
            S3Store::new(grant(&server.endpoint, "first-token", 3600, clock.now()), http_client().unwrap(), clock)
                .unwrap()
                .tuned(1_000_000, Duration::from_millis(5))
                .downloading(RANGE, SILENCE, GIVE_UP);
        (server, store, bytes, tempfile::tempdir().unwrap())
    }

    fn names_in(folder: &Path) -> Vec<String> {
        std::fs::read_dir(folder).unwrap().map(|entry| entry.unwrap().file_name().into_string().unwrap()).collect()
    }

    /// The limit that cut a big file off was on a request from start to end. Here each range takes three times as long as
    /// a request may be silent, and the file arrives whole.
    #[tokio::test]
    async fn a_file_on_a_slow_line_arrives_whole_however_long_it_takes() {
        let (server, store, bytes, folder) = holding(300_000).await;
        server.state.lock().unwrap().pace = Some(60_000);
        let path = folder.path().join("model.safetensors");
        let began = Instant::now();

        assert_eq!(store.download(&key(), &path).await, Ok(300_000));

        assert!(began.elapsed() > SILENCE * 2, "{:?}", began.elapsed());
        assert_eq!(std::fs::read(&path).unwrap(), bytes);
        assert_eq!(names_in(folder.path()), ["model.safetensors"]);
        assert_eq!(store.arrived(), 300_000);
    }

    #[tokio::test]
    async fn a_connection_cut_in_the_middle_costs_only_what_it_hadnt_brought() {
        let (server, store, bytes, folder) = holding(450_000).await;
        server.state.lock().unwrap().cut.insert(RANGE, 30_000);
        let path = folder.path().join("model.safetensors");

        assert_eq!(store.download(&key(), &path).await, Ok(450_000));

        assert_eq!(std::fs::read(&path).unwrap(), bytes);
        let state = server.state.lock().unwrap();
        assert_eq!(state.served, 450_000, "not a byte was sent twice");
        let mut asked: Vec<(u64, u64)> = state.gets.iter().map(|(range, _)| range.unwrap()).collect();
        asked.sort_unstable();
        assert_eq!(
            asked,
            [
                (0, 99_999),
                (100_000, 199_999),
                (130_000, 199_999),
                (200_000, 299_999),
                (300_000, 399_999),
                (400_000, 449_999)
            ],
            "only the range that was cut is asked for again, and only its rest"
        );
    }

    #[tokio::test]
    async fn a_request_that_goes_quiet_is_dropped_and_its_rest_asked_for_again() {
        let (server, store, bytes, folder) = holding(250_000).await;
        server.state.lock().unwrap().hang.insert(RANGE, 10_000);
        let path = folder.path().join("model.safetensors");

        assert_eq!(store.download(&key(), &path).await, Ok(250_000));

        assert_eq!(std::fs::read(&path).unwrap(), bytes);
        assert!(server.state.lock().unwrap().gets.iter().any(|(range, _)| *range == Some((110_000, 199_999))));
    }

    #[tokio::test]
    async fn a_range_is_given_up_by_silence_and_never_by_a_count_of_tries() {
        let (server, store, bytes, folder) = holding(150_000).await;
        server.state.lock().unwrap().refuse_gets.insert(RANGE, 12);
        let path = folder.path().join("model.safetensors");
        assert_eq!(store.download(&key(), &path).await, Ok(150_000), "refused twelve times, then answered");
        assert_eq!(std::fs::read(&path).unwrap(), bytes);

        server.state.lock().unwrap().refuse_gets.insert(RANGE, u32::MAX);
        let began = Instant::now();
        let error = store.download(&key(), &folder.path().join("again")).await.unwrap_err();

        assert!(began.elapsed() >= GIVE_UP, "{:?}", began.elapsed());
        assert!(matches!(&error, StorageError::Failed(why) if why.contains("nothing arrived")), "{error}");
        assert_eq!(names_in(folder.path()), ["model.safetensors"], "nothing of the failed one is left");
    }

    #[tokio::test]
    async fn an_object_replaced_between_two_ranges_is_refused() {
        let (server, store, _, folder) = holding(600_000).await;
        server.state.lock().unwrap().when_get.insert(
            5 * RANGE,
            Box::new(|objects| {
                objects.insert(key(), vec![7; 600_000]);
            }),
        );

        let error = store.download(&key(), &folder.path().join("model.safetensors")).await.unwrap_err();

        assert!(matches!(&error, StorageError::Failed(why) if why.contains("replaced")), "{error}");
        assert!(names_in(folder.path()).is_empty(), "no file of two versions, under any name");
    }

    #[tokio::test]
    async fn an_answer_that_isnt_the_range_asked_for_is_refused_at_once() {
        for (wrong, said) in [
            (Wrong::Whole, "whole object"),
            (Wrong::ShorterRange, "with the part asked for"),
            (Wrong::ShortBody, "less than the part asked for"),
        ] {
            let (server, store, _, folder) = holding(250_000).await;
            server.state.lock().unwrap().wrong = Some(wrong);

            let error = store.download(&key(), &folder.path().join("model.safetensors")).await.unwrap_err();

            assert!(matches!(&error, StorageError::Failed(why) if why.contains(said)), "{wrong:?}: {error}");
            assert!(names_in(folder.path()).is_empty(), "{wrong:?}");
        }
    }

    /// Grants last 15 minutes and are refreshed after half of that (ADR 0090). Each range is signed when it's asked for.
    #[tokio::test]
    async fn a_download_longer_than_its_grant_finishes_on_the_new_one() {
        let server = FakeS3::start().await;
        let bytes = vec![3; 1_000_000];
        server.state.lock().unwrap().objects.insert(key(), bytes.clone());
        let clock = Arc::new(FakeLeaseClock::default());
        let first = grant(&server.endpoint, "first-token", 900, clock.now());
        let store = Arc::new(
            S3Store::new(first, http_client().unwrap(), Arc::clone(&clock) as Arc<dyn LeaseClock>)
                .unwrap()
                .downloading(RANGE, SILENCE, GIVE_UP),
        );
        {
            let (store, clock, endpoint) = (Arc::clone(&store), Arc::clone(&clock), server.endpoint.clone());
            server.state.lock().unwrap().when_get.insert(
                4 * RANGE,
                Box::new(move |_| {
                    clock.advance(Duration::from_mins(8));
                    store.replace(grant(&endpoint, "second-token", 900, clock.now())).unwrap();
                    clock.advance(Duration::from_mins(8));
                }),
            );
        }
        let folder = tempfile::tempdir().unwrap();
        let path = folder.path().join("model.safetensors");

        assert_eq!(store.download(&key(), &path).await, Ok(1_000_000));

        assert_eq!(std::fs::read(&path).unwrap(), bytes);
        let state = server.state.lock().unwrap();
        let tokens: Vec<&str> = state.gets.iter().map(|(_, token)| token.as_str()).collect();
        assert_eq!(tokens.first(), Some(&"first-token"));
        assert_eq!(tokens.last(), Some(&"second-token"));
    }

    #[tokio::test]
    async fn a_grant_that_has_run_out_stops_a_download_at_once() {
        let server = FakeS3::start().await;
        server.state.lock().unwrap().objects.insert(key(), vec![3; 500_000]);
        let clock = Arc::new(FakeLeaseClock::default());
        let first = grant(&server.endpoint, "first-token", 900, clock.now());
        let store = S3Store::new(first, http_client().unwrap(), Arc::clone(&clock) as Arc<dyn LeaseClock>)
            .unwrap()
            .downloading(RANGE, SILENCE, GIVE_UP);
        let over = Arc::clone(&clock);
        server.state.lock().unwrap().when_get.insert(0, Box::new(move |_| over.advance(Duration::from_mins(20))));
        let folder = tempfile::tempdir().unwrap();
        let began = Instant::now();

        let error = store.download(&key(), &folder.path().join("model.safetensors")).await.unwrap_err();

        assert_eq!(error, StorageError::Expired);
        assert!(began.elapsed() < GIVE_UP, "not retried: {:?}", began.elapsed());
    }

    #[tokio::test]
    async fn a_store_never_has_more_than_four_ranges_under_way() {
        let (server, store, bytes, folder) = holding(800_000).await;
        server.state.lock().unwrap().pace = Some(2_000_000);
        let (one, two) = (folder.path().join("one"), folder.path().join("two"));
        let key = key();

        let (first, second) = tokio::join!(store.download(&key, &one), store.download(&key, &two));

        assert_eq!((first, second), (Ok(800_000), Ok(800_000)));
        assert_eq!(std::fs::read(&two).unwrap(), bytes);
        assert_eq!(server.state.lock().unwrap().most_at_once, 4);
    }

    #[tokio::test]
    async fn an_empty_object_is_an_empty_file_and_a_missing_one_is_said() {
        let (server, store, _, folder) = holding(0).await;
        let path = folder.path().join("empty");

        assert_eq!(store.download(&key(), &path).await, Ok(0));
        assert_eq!(std::fs::read(&path).unwrap(), b"");

        let missing = format!("{PREFIX}nothing");
        let error = store.download(&missing, &folder.path().join("nothing")).await.unwrap_err();
        assert_eq!(error, StorageError::NotFound(missing));
        assert_eq!(server.state.lock().unwrap().requests, 3, "asked once each: an empty one twice, to be sure");
    }
}
