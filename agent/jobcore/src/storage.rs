//! Object storage through a session's storage grants (ADR 0016, proto/README.md "Storage layout").
//!
//! A grant is short-lived S3 credentials scoped to a few prefixes, enforced by storage itself. The
//! agent checks the scope too, before any request, so a bug can't even try to write outside it, and
//! it stops using a grant once its `expires_in` has run out on the lease clock.
//!
//! Requests are signed by `rusty-s3`, which does no I/O and never looks for credentials of its own,
//! and sent with `reqwest` over our own rustls config: the ring provider, and the operating system's
//! trust store, since storage presents a public certificate.
//!
//! The client has no time limit of its own but for connecting: every request is given the one that suits what it moves.
//! A download has none on the whole of it ([`ranges`]); a part of a file going up has one that grows with its size.

mod ranges;

use std::fmt;
use std::future::Future;
use std::path::Path;
use std::pin::Pin;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, PoisonError, RwLock};
use std::time::Duration;

use agent_proto::v1::{StorageGrant, StoragePermission};
use jiff::{SignedDuration, Timestamp};
use rustls_platform_verifier::BuilderVerifierExt;
use rusty_s3::actions::{CreateMultipartUpload, ListObjectsV2, S3Action};
use rusty_s3::{Bucket, Credentials, UrlStyle};
use sha2::{Digest, Sha256};
use tokio::io::AsyncReadExt;

use crate::lease_clock::LeaseClock;
use ranges::Downloads;
pub use ranges::{GIVE_UP_AFTER, IN_FLIGHT, RANGE_BYTES, SILENCE};

/// How far storage's clock must be from the one a refused request was signed by for the refusal to be about the time.
const CLOCK_IS_WRONG: i64 = 60;
/// How long each signed request stays valid.
const SIGNED_FOR: Duration = Duration::from_mins(15);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
/// How long a small request may take, start to end; a part of a file going up has this and more, for its size.
const REQUEST_TIMEOUT: Duration = Duration::from_secs(120);
/// The slowest line a part of a file is given the time to go up on.
const SLOWEST_UPLOAD_BYTES_PER_SECOND: u64 = 32 * 1024;
/// R2 signs as `auto`; `MinIO`, configured without a region, accepts any.
const REGION: &str = "auto";
/// A file is uploaded in parts of this size, so a 2 GiB checkpoint never sits in memory whole. Storage's minimum for
/// every part but the last is 5 MiB.
pub const PART_BYTES: usize = 16 * 1024 * 1024;
/// How many times a request of a file upload is tried (each part, and the two calls around them) before it fails.
const UPLOAD_TRIES: u32 = 3;
/// The pause before a retry is this times the number of tries so far.
const RETRY_DELAY: Duration = Duration::from_secs(1);

/// The HTTP client storage requests go through ([`http_client`] makes one).
pub use reqwest::Client as HttpClient;

/// A boxed future, for a trait the runner can hold as `dyn`.
pub type StorageFuture<'a, T> = Pin<Box<dyn Future<Output = Result<T, StorageError>> + Send + 'a>>;

/// What went wrong with storage.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StorageError {
    /// The key is outside the grant's prefixes, or a write through a read-only grant. Never sent.
    OutOfScope(String),
    /// The grant's lifetime has run out on the lease clock.
    Expired,
    /// Storage answered with an error, or couldn't be reached.
    Failed(String),
    /// The object doesn't exist.
    NotFound(String),
}

impl fmt::Display for StorageError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::OutOfScope(what) => write!(f, "outside the storage grant: {what}"),
            Self::Expired => f.write_str("the storage grant has expired"),
            Self::Failed(e) => write!(f, "storage failed: {e}"),
            Self::NotFound(key) => write!(f, "{key} doesn't exist"),
        }
    }
}

impl std::error::Error for StorageError {}

/// The objects a job reads and writes, through one grant.
pub trait ObjectStore: Send + Sync {
    /// Writes `body` at `key`.
    fn put<'a>(&'a self, key: &'a str, body: Vec<u8>) -> StorageFuture<'a, ()>;
    /// Reads the object at `key`.
    fn get<'a>(&'a self, key: &'a str) -> StorageFuture<'a, Vec<u8>>;
    /// Every key under `prefix`.
    fn list<'a>(&'a self, prefix: &'a str) -> StorageFuture<'a, Vec<String>>;
    /// Streams the object at `key` into a file at `path`, never holding it all in memory, and returns how many bytes
    /// were written. The file takes that name only once it's whole; one already there is replaced. A slow line makes it
    /// slow, never failed: it fails only when nothing arrives ([`GIVE_UP_AFTER`]), or asking again can't help.
    fn download<'a>(&'a self, key: &'a str, path: &'a Path) -> StorageFuture<'a, u64>;
    /// Reads the object at `key` into memory, as patiently as [`ObjectStore::download`] and counted by
    /// [`ObjectStore::arrived`] the same: `None` for one that isn't exactly `length` bytes. For a piece of a file.
    fn fetch<'a>(&'a self, key: &'a str, length: u64) -> StorageFuture<'a, Option<Vec<u8>>>;
    /// The bytes downloads through this store have brought so far, to say how far staging has got.
    fn arrived(&self) -> u64;
    /// Uploads an opened file to `key` a part at a time, never holding more than one part in memory, retrying each
    /// part, and returns the file's size and SHA-256 as read. The caller opens it, so a caller that doesn't trust a path
    /// (the runner reading a folder a job writes) can open it safely.
    fn put_file<'a>(&'a self, key: &'a str, file: std::fs::File) -> StorageFuture<'a, Uploaded>;
    /// [`ObjectStore::put_file`] with little time left to do it in (ADR 0091): no part is waited for so long that one
    /// stuck connection uses up what's left.
    fn put_file_in_a_hurry<'a>(&'a self, key: &'a str, file: std::fs::File) -> StorageFuture<'a, Uploaded> {
        self.put_file(key, file)
    }
}

/// A file as it was uploaded.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Uploaded {
    /// Its size in bytes.
    pub size: u64,
    /// Its SHA-256, in lower-case hex.
    pub sha256: String,
}

/// Lower-case hex of `bytes`.
#[must_use]
pub fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    })
}

/// A storage grant as the agent holds it. Its secrets never reach a log: [`fmt::Debug`] leaves them
/// out.
#[derive(Clone)]
pub struct Grant {
    endpoint: reqwest::Url,
    bucket: String,
    access_key_id: String,
    secret_access_key: String,
    session_token: String,
    prefixes: Vec<String>,
    writable: bool,
    /// When it stops being usable, on the lease clock.
    expires_at: Duration,
}

impl fmt::Debug for Grant {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Grant")
            .field("bucket", &self.bucket)
            .field("prefixes", &self.prefixes)
            .field("writable", &self.writable)
            .finish_non_exhaustive()
    }
}

impl Grant {
    /// Checks a grant from a `StartSession` against the proto's rules; `received_at` is the lease
    /// clock when it arrived, from which `expires_in` counts.
    ///
    /// # Errors
    /// Why the grant is invalid. The message never contains a secret.
    pub fn from_message(grant: &StorageGrant, received_at: Duration) -> Result<Self, String> {
        let endpoint = reqwest::Url::parse(&grant.endpoint).map_err(|_| "the grant's endpoint isn't a URL")?;
        if !matches!(endpoint.scheme(), "http" | "https") || endpoint.host_str().is_none() {
            return Err("the grant's endpoint must be an http or https URL with a host".to_owned());
        }
        if grant.bucket.is_empty() || grant.access_key_id.is_empty() || grant.secret_access_key.is_empty() {
            return Err("the grant lacks a bucket or keys".to_owned());
        }
        if grant.session_token.is_empty() {
            return Err("the grant lacks a session token".to_owned());
        }
        if grant.prefixes.is_empty() || grant.prefixes.iter().any(|prefix| !valid_prefix(prefix)) {
            return Err("the grant's prefixes must be non-empty and each end in /".to_owned());
        }
        let writable = match grant.permission() {
            StoragePermission::ReadWrite => true,
            StoragePermission::ReadOnly => false,
            StoragePermission::Unspecified => return Err("the grant has no permission".to_owned()),
        };
        let expires_in = grant
            .expires_in
            .and_then(|value| Duration::try_from(value).ok())
            .filter(|value| !value.is_zero())
            .ok_or("the grant has no expiry")?;
        Ok(Self {
            endpoint,
            bucket: grant.bucket.clone(),
            access_key_id: grant.access_key_id.clone(),
            secret_access_key: grant.secret_access_key.clone(),
            session_token: grant.session_token.clone(),
            prefixes: grant.prefixes.clone(),
            writable,
            expires_at: received_at + expires_in,
        })
    }

    /// The prefixes it covers.
    #[must_use]
    pub fn prefixes(&self) -> &[String] {
        &self.prefixes
    }

    /// Whether `key` (an object, or a prefix to list) is inside the grant, for a write or a read.
    ///
    /// # Errors
    /// [`StorageError::OutOfScope`] if not.
    pub fn check(&self, key: &str, write: bool) -> Result<(), StorageError> {
        if write && !self.writable {
            return Err(StorageError::OutOfScope(format!("{key} (the grant is read-only)")));
        }
        if key.split('/').any(|part| part == ".." || part == ".") {
            return Err(StorageError::OutOfScope(key.to_owned()));
        }
        if self.prefixes.iter().any(|prefix| key.starts_with(prefix.as_str()) && key.len() > prefix.len()) {
            Ok(())
        } else {
            Err(StorageError::OutOfScope(key.to_owned()))
        }
    }

    fn live(&self, clock: &dyn LeaseClock) -> Result<(), StorageError> {
        if clock.now() >= self.expires_at { Err(StorageError::Expired) } else { Ok(()) }
    }
}

fn valid_prefix(prefix: &str) -> bool {
    prefix.ends_with('/') && prefix.len() > 1 && !prefix.starts_with('/') && !prefix.split('/').any(|p| p == "..")
}

/// The HTTP client for storage.
///
/// # Errors
/// If the operating system's trust store can't be loaded.
pub fn http_client() -> Result<reqwest::Client, String> {
    http_client_resolving(&[])
}

/// [`http_client`], with some names answered by the given addresses instead of by DNS (the port in an address is ignored; the
/// URL's is used). For a development distribution on a Mac, where the stack's `localhost` is the host's, not the distribution's.
///
/// # Errors
/// If the operating system's trust store can't be loaded.
pub fn http_client_resolving(names: &[(&str, std::net::SocketAddr)]) -> Result<reqwest::Client, String> {
    let tls = rustls::ClientConfig::builder_with_provider(crate::tls::provider())
        .with_safe_default_protocol_versions()
        .and_then(BuilderVerifierExt::with_platform_verifier)
        .map_err(|e| format!("storage TLS couldn't be set up: {e}"))?
        .with_no_client_auth();
    let mut builder = reqwest::Client::builder().use_preconfigured_tls(tls).connect_timeout(CONNECT_TIMEOUT);
    for (name, address) in names {
        builder = builder.resolve(name, *address);
    }
    builder.build().map_err(|e| format!("the storage client couldn't be built: {e}"))
}

/// S3-compatible storage through one grant, which `RefreshCredentials` can replace while the job runs.
///
/// A request is signed for a moment, and storage refuses one signed for another hour than its own. The laptop's clock can
/// be hours wrong, or jump (and the Linux space's falls behind over a sleep), so requests are signed by storage's clock:
/// how far it is from ours is read from every answer's `Date`, and a request refused because we didn't know yet is signed
/// again. A grant's own life is on the lease clock and never on either.
pub struct S3Store {
    requests: Requests,
    downloads: Downloads,
    part_bytes: usize,
    retry_delay: Duration,
}

/// What it takes to send a request, shared with the tasks of a download.
#[derive(Clone)]
struct Requests {
    signed: Arc<RwLock<Signed>>,
    /// Storage's clock less ours, in seconds.
    ahead: Arc<AtomicI64>,
    http: reqwest::Client,
    clock: Arc<dyn LeaseClock>,
}

/// A grant and what it signs with.
#[derive(Clone)]
struct Signed {
    grant: Grant,
    bucket: Bucket,
    credentials: Credentials,
}

impl Signed {
    fn new(grant: Grant) -> Result<Self, String> {
        let bucket = Bucket::new(grant.endpoint.clone(), UrlStyle::Path, grant.bucket.clone(), REGION)
            .map_err(|e| format!("the grant's bucket isn't usable: {e}"))?;
        let credentials = Credentials::new_with_token(
            grant.access_key_id.clone(),
            grant.secret_access_key.clone(),
            grant.session_token.clone(),
        );
        Ok(Self { grant, bucket, credentials })
    }
}

impl S3Store {
    /// A store for `grant`.
    ///
    /// # Errors
    /// If the grant's endpoint and bucket don't make a bucket URL.
    pub fn new(grant: Grant, http: reqwest::Client, clock: Arc<dyn LeaseClock>) -> Result<Self, String> {
        let signed = Arc::new(RwLock::new(Signed::new(grant)?));
        Ok(Self {
            requests: Requests { signed, ahead: Arc::new(AtomicI64::new(0)), http, clock },
            downloads: Downloads::new(),
            part_bytes: PART_BYTES,
            retry_delay: RETRY_DELAY,
        })
    }

    /// Uploads files in parts of `part_bytes` and pauses `retry_delay` times the tries so far between retries, for
    /// tests against a server that takes any size of part.
    #[must_use]
    pub fn tuned(mut self, part_bytes: usize, retry_delay: Duration) -> Self {
        self.part_bytes = part_bytes.max(1);
        self.retry_delay = retry_delay;
        self
    }

    /// Downloads in ranges of `range_bytes`, drops a request that's quiet for `silence`, and gives a download up when
    /// nothing has arrived for `give_up`, for tests that shouldn't take minutes.
    #[must_use]
    pub fn downloading(mut self, range_bytes: u64, silence: Duration, give_up: Duration) -> Self {
        self.downloads.range_bytes = range_bytes.max(1);
        self.downloads.silence = silence;
        self.downloads.give_up = give_up;
        self
    }

    /// Swaps in fresh credentials for the same scope. Requests already under way finish with the old ones.
    ///
    /// # Errors
    /// If the new grant covers different prefixes or a different permission, or isn't usable.
    pub fn replace(&self, grant: Grant) -> Result<(), String> {
        let mut signed = self.requests.signed.write().unwrap_or_else(PoisonError::into_inner);
        if grant.prefixes != signed.grant.prefixes || grant.writable != signed.grant.writable {
            return Err("the new grant doesn't cover the same prefixes with the same permission".to_owned());
        }
        *signed = Signed::new(grant)?;
        Ok(())
    }

    /// [`Requests::send`].
    async fn send<F>(
        &self,
        key: &str,
        write: bool,
        within: Duration,
        make: F,
    ) -> Result<reqwest::Response, StorageError>
    where
        F: Fn(&Signed, &Timestamp) -> reqwest::RequestBuilder,
    {
        self.requests.send(key, write, within, make).await
    }
}

impl Requests {
    /// The current grant, for one request.
    fn current(&self) -> Signed {
        self.signed.read().unwrap_or_else(PoisonError::into_inner).clone()
    }

    /// Sends the request `make` makes, giving it `within` from start to end, and takes only a success.
    async fn send<F>(
        &self,
        key: &str,
        write: bool,
        within: Duration,
        make: F,
    ) -> Result<reqwest::Response, StorageError>
    where
        F: Fn(&Signed, &Timestamp) -> reqwest::RequestBuilder,
    {
        let response = self.send_any(key, write, Some(within), make).await?;
        match response.status() {
            status if status.is_success() => Ok(response),
            reqwest::StatusCode::NOT_FOUND => Err(StorageError::NotFound(key.to_owned())),
            status => Err(StorageError::Failed(format!("{status} for {key}"))),
        }
    }

    /// Sends the request `make` makes from the current grant, signed by storage's clock; `write` is whether it changes
    /// anything. Refused for its time, it's signed again for the time storage said it is, once. Whatever else storage
    /// answers is the caller's to read. With no `within`, nothing limits how long the answer takes to arrive.
    async fn send_any<F>(
        &self,
        key: &str,
        write: bool,
        within: Option<Duration>,
        make: F,
    ) -> Result<reqwest::Response, StorageError>
    where
        F: Fn(&Signed, &Timestamp) -> reqwest::RequestBuilder,
    {
        let mut again = true;
        loop {
            let signed = self.current();
            signed.grant.check(key, write)?;
            signed.grant.live(self.clock.as_ref())?;
            let ahead = self.ahead.load(Ordering::Relaxed);
            let at =
                Timestamp::now().saturating_add(SignedDuration::from_secs(ahead)).unwrap_or_else(|_| Timestamp::now());
            let mut request = make(&signed, &at);
            if let Some(within) = within {
                request = request.timeout(within);
            }
            let response = request.send().await.map_err(|e| StorageError::Failed(describe(&e)))?;
            let now_ahead = self.learn_the_time(&response).unwrap_or(ahead);
            // S3 answers 403, R2 400 for one that's over.
            if response.status().is_client_error() && again && (now_ahead - ahead).abs() >= CLOCK_IS_WRONG {
                tracing::warn!(ahead = now_ahead, "this machine's clock is wrong by storage's; signing by storage's");
                again = false;
                continue;
            }
            return Ok(response);
        }
    }

    /// Reads storage's clock off an answer: how many seconds it's ahead of ours, if the answer says.
    fn learn_the_time(&self, response: &reqwest::Response) -> Option<i64> {
        let date = response.headers().get(reqwest::header::DATE)?.to_str().ok()?;
        let theirs = jiff::fmt::rfc2822::DateTimeParser::new().parse_timestamp(date).ok()?;
        let ahead = theirs.as_second() - Timestamp::now().as_second();
        self.ahead.store(ahead, Ordering::Relaxed);
        Some(ahead)
    }
}

impl S3Store {
    /// Runs one request of a file upload up to [`UPLOAD_TRIES`] times. A grant problem is final at once.
    async fn retrying<T, F, Fut>(&self, mut attempt: F) -> Result<T, StorageError>
    where
        F: FnMut() -> Fut,
        Fut: Future<Output = Result<T, StorageError>>,
    {
        let mut tried = 0;
        loop {
            tried += 1;
            match attempt().await {
                Err(StorageError::Failed(reason)) if tried < UPLOAD_TRIES => {
                    tracing::warn!(tried, %reason, "a request of an upload failed; trying again");
                    tokio::time::sleep(self.retry_delay * tried).await;
                }
                other => return other,
            }
        }
    }

    /// One whole object in one request, for a file that's no bigger than a part.
    async fn put_small(&self, key: &str, body: Vec<u8>, at_most: Option<Duration>) -> Result<(), StorageError> {
        let within = time_to_send(body.len(), at_most);
        self.retrying(|| async {
            self.send(key, true, within, |signed, at| {
                let action = signed.bucket.put_object(Some(&signed.credentials), key);
                self.requests.http.put(action.sign_with_time(SIGNED_FOR, at)).body(body.clone())
            })
            .await
            .map(|_| ())
        })
        .await
    }

    async fn start_multipart(&self, key: &str) -> Result<String, StorageError> {
        self.retrying(|| async {
            let start = |signed: &Signed, at: &Timestamp| {
                let action = signed.bucket.create_multipart_upload(Some(&signed.credentials), key);
                self.requests.http.post(action.sign_with_time(SIGNED_FOR, at))
            };
            let response = self.send(key, true, REQUEST_TIMEOUT, start).await?;
            let text = response.text().await.map_err(|e| StorageError::Failed(describe(&e)))?;
            CreateMultipartUpload::parse_response(&text)
                .map(|parsed| parsed.upload_id().to_owned())
                .map_err(|e| StorageError::Failed(format!("the upload's start didn't parse: {e}")))
        })
        .await
    }

    async fn put_part(
        &self,
        key: &str,
        upload_id: &str,
        number: u16,
        body: &[u8],
        at_most: Option<Duration>,
    ) -> Result<String, StorageError> {
        let within = time_to_send(body.len(), at_most);
        self.retrying(|| async {
            let part = |signed: &Signed, at: &Timestamp| {
                let action = signed.bucket.upload_part(Some(&signed.credentials), key, number, upload_id);
                self.requests.http.put(action.sign_with_time(SIGNED_FOR, at)).body(body.to_vec())
            };
            let response = self.send(key, true, within, part).await?;
            response
                .headers()
                .get(reqwest::header::ETAG)
                .and_then(|etag| etag.to_str().ok())
                .map(str::to_owned)
                .ok_or_else(|| StorageError::Failed("storage took a part but gave no ETag".to_owned()))
        })
        .await
    }

    async fn finish_multipart(&self, key: &str, upload_id: &str, etags: &[String]) -> Result<(), StorageError> {
        self.retrying(|| async {
            self.send(key, true, REQUEST_TIMEOUT, |signed, at| {
                let etags = etags.iter().map(String::as_str);
                let action = signed.bucket.complete_multipart_upload(Some(&signed.credentials), key, upload_id, etags);
                let url = action.sign_with_time(SIGNED_FOR, at);
                self.requests.http.post(url).body(action.body())
            })
            .await
            .map(|_| ())
        })
        .await
    }

    /// The answer to reading one small object.
    async fn read(&self, key: &str) -> Result<reqwest::Response, StorageError> {
        self.send(key, false, REQUEST_TIMEOUT, |signed, at| {
            let action = signed.bucket.get_object(Some(&signed.credentials), key);
            self.requests.http.get(action.sign_with_time(SIGNED_FOR, at))
        })
        .await
    }

    /// Gives up an upload so storage doesn't keep its parts. Best effort: a grant that has run out can't.
    async fn abort_multipart(&self, key: &str, upload_id: &str) {
        let abort = |signed: &Signed, at: &Timestamp| {
            let action = signed.bucket.abort_multipart_upload(Some(&signed.credentials), key, upload_id);
            self.requests.http.delete(action.sign_with_time(SIGNED_FOR, at))
        };
        if let Err(error) = self.send(key, true, REQUEST_TIMEOUT, abort).await {
            tracing::debug!(%error, "an unfinished upload couldn't be aborted");
        }
    }

    async fn upload_file(
        &self,
        key: &str,
        file: std::fs::File,
        at_most: Option<Duration>,
    ) -> Result<Uploaded, StorageError> {
        let local = |e: std::io::Error| StorageError::Failed(format!("reading the file to upload failed: {e}"));
        {
            let signed = self.requests.current();
            signed.grant.check(key, true)?;
            signed.grant.live(self.requests.clock.as_ref())?;
        }
        let mut file = tokio::fs::File::from_std(file);
        let small = file.metadata().await.map_err(local)?.len() <= self.part_bytes as u64;
        let mut hasher = Sha256::new();
        let mut total = 0_u64;
        let mut upload: Option<(String, Vec<String>)> = None;
        let outcome: Result<(), StorageError> = async {
            loop {
                let mut part = vec![0_u8; self.part_bytes];
                let mut filled = 0;
                while filled < part.len() {
                    let read = file.read(&mut part[filled..]).await.map_err(local)?;
                    if read == 0 {
                        break;
                    }
                    filled += read;
                }
                part.truncate(filled);
                hasher.update(&part);
                total += filled as u64;
                let last = filled < self.part_bytes;
                match &mut upload {
                    None if last || small => return self.put_small(key, part, at_most).await,
                    None => {
                        let id = self.start_multipart(key).await?;
                        upload = Some((id, Vec::new()));
                    }
                    Some(_) => {}
                }
                let (id, etags) = upload.as_mut().expect("a multipart upload was started above");
                if !part.is_empty() {
                    let number = u16::try_from(etags.len() + 1)
                        .map_err(|_| StorageError::Failed("the file needs more than 65,535 parts".to_owned()))?;
                    etags.push(self.put_part(key, id, number, &part, at_most).await?);
                }
                if last {
                    return self.finish_multipart(key, id, etags).await;
                }
            }
        }
        .await;
        match outcome {
            Ok(()) => Ok(Uploaded { size: total, sha256: hex(&hasher.finalize()) }),
            Err(error) => {
                if let Some((id, _)) = &upload {
                    self.abort_multipart(key, id).await;
                }
                Err(error)
            }
        }
    }
}

/// How long sending `bytes` may take: a small request's time, and what the slowest line needs for them, but never more
/// than `at_most`.
fn time_to_send(bytes: usize, at_most: Option<Duration>) -> Duration {
    let needs = REQUEST_TIMEOUT + Duration::from_secs(bytes as u64 / SLOWEST_UPLOAD_BYTES_PER_SECOND);
    at_most.map_or(needs, |most| needs.min(most))
}

/// A transport error without its URL, which carries a signature and session token: what kind of
/// failure it was, then its causes.
fn describe(error: &reqwest::Error) -> String {
    let mut text = if error.is_timeout() {
        "timed out"
    } else if error.is_connect() {
        "couldn't connect"
    } else if error.is_body() || error.is_decode() {
        "the response body failed"
    } else {
        "the request failed"
    }
    .to_owned();
    let mut source = std::error::Error::source(error);
    while let Some(cause) = source {
        text.push_str(": ");
        text.push_str(&cause.to_string());
        source = cause.source();
    }
    text
}

impl ObjectStore for S3Store {
    fn put<'a>(&'a self, key: &'a str, body: Vec<u8>) -> StorageFuture<'a, ()> {
        Box::pin(async move {
            self.send(key, true, REQUEST_TIMEOUT, |signed, at| {
                let action = signed.bucket.put_object(Some(&signed.credentials), key);
                self.requests.http.put(action.sign_with_time(SIGNED_FOR, at)).body(body.clone())
            })
            .await
            .map(|_| ())
        })
    }

    fn get<'a>(&'a self, key: &'a str) -> StorageFuture<'a, Vec<u8>> {
        Box::pin(async move {
            let response = self.read(key).await?;
            let body = response.bytes().await.map_err(|e| StorageError::Failed(describe(&e)))?;
            Ok(body.to_vec())
        })
    }

    fn put_file<'a>(&'a self, key: &'a str, file: std::fs::File) -> StorageFuture<'a, Uploaded> {
        Box::pin(self.upload_file(key, file, None))
    }

    fn put_file_in_a_hurry<'a>(&'a self, key: &'a str, file: std::fs::File) -> StorageFuture<'a, Uploaded> {
        Box::pin(self.upload_file(key, file, Some(REQUEST_TIMEOUT)))
    }

    fn download<'a>(&'a self, key: &'a str, path: &'a Path) -> StorageFuture<'a, u64> {
        Box::pin(ranges::download(self.requests.clone(), self.downloads.clone(), key, path, self.retry_delay))
    }

    fn fetch<'a>(&'a self, key: &'a str, length: u64) -> StorageFuture<'a, Option<Vec<u8>>> {
        Box::pin(ranges::piece(self.requests.clone(), self.downloads.clone(), key, length, self.retry_delay))
    }

    fn arrived(&self) -> u64 {
        self.downloads.arrived()
    }

    fn list<'a>(&'a self, prefix: &'a str) -> StorageFuture<'a, Vec<String>> {
        Box::pin(async move {
            let mut keys = Vec::new();
            let mut token: Option<String> = None;
            loop {
                let page = |signed: &Signed, at: &Timestamp| {
                    let mut action = signed.bucket.list_objects_v2(Some(&signed.credentials));
                    action.with_prefix(prefix);
                    if let Some(token) = &token {
                        action.with_continuation_token(token.clone());
                    }
                    self.requests.http.get(action.sign_with_time(SIGNED_FOR, at))
                };
                let response = self.send(prefix, false, REQUEST_TIMEOUT, page).await?;
                let text = response.text().await.map_err(|e| StorageError::Failed(describe(&e)))?;
                let page = ListObjectsV2::parse_response(&text)
                    .map_err(|e| StorageError::Failed(format!("the listing didn't parse: {e}")))?;
                keys.extend(page.contents.into_iter().map(|object| object.key));
                match page.next_continuation_token {
                    Some(next) => token = Some(next),
                    None => return Ok(keys),
                }
            }
        })
    }
}

/// Storage in memory with a grant's scope checks, for testing what reads and writes it without a server.
#[cfg(any(test, feature = "testing"))]
#[allow(clippy::missing_panics_doc)] // Test doubles: a poisoned lock or an invalid fixture is a bug in the test.
pub mod testing {
    use std::collections::BTreeMap;
    use std::path::Path;
    use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
    use std::sync::{Arc, Mutex};
    use std::time::Duration;

    use agent_proto::v1::{StorageGrant, StoragePermission};

    use super::{Grant, ObjectStore, StorageError, StorageFuture};

    /// Every object, by key.
    pub type Objects = Arc<Mutex<BTreeMap<String, Vec<u8>>>>;

    pub struct MemoryStore {
        grant: Grant,
        objects: Objects,
        /// Writes refused before the next one is let through.
        failing_puts: AtomicU32,
        /// Bytes downloaded through it.
        arrived: AtomicU64,
        /// How long each download takes.
        download_takes: Duration,
    }

    impl MemoryStore {
        pub fn new(objects: &Objects, prefixes: &[&str], writable: bool) -> Self {
            let message = StorageGrant {
                endpoint: "http://storage.invalid".to_owned(),
                bucket: "idleo-test".to_owned(),
                access_key_id: "TESTKEY".to_owned(),
                secret_access_key: "test-secret".to_owned(),
                session_token: "test-token".to_owned(),
                prefixes: prefixes.iter().map(|&prefix| prefix.to_owned()).collect(),
                permission: if writable { StoragePermission::ReadWrite } else { StoragePermission::ReadOnly }.into(),
                expires_in: Some(prost_types::Duration { seconds: 3600, nanos: 0 }),
            };
            Self {
                grant: Grant::from_message(&message, Duration::ZERO).expect("a valid test grant"),
                objects: Arc::clone(objects),
                failing_puts: AtomicU32::new(0),
                arrived: AtomicU64::new(0),
                download_takes: Duration::ZERO,
            }
        }

        /// Makes each download take `takes`, as on a slow line.
        #[must_use]
        pub fn slowly(mut self, takes: Duration) -> Self {
            self.download_takes = takes;
            self
        }

        /// The grant it checks keys against.
        pub fn grant(&self) -> Grant {
            self.grant.clone()
        }

        /// Refuses the next `count` writes, as storage that's briefly down would.
        pub fn fail_puts(&self, count: u32) {
            self.failing_puts.store(count, Ordering::SeqCst);
        }
    }

    impl ObjectStore for MemoryStore {
        fn put<'a>(&'a self, key: &'a str, body: Vec<u8>) -> StorageFuture<'a, ()> {
            Box::pin(async move {
                self.grant.check(key, true)?;
                if self.failing_puts.try_update(Ordering::SeqCst, Ordering::SeqCst, |left| left.checked_sub(1)).is_ok()
                {
                    return Err(StorageError::Failed("storage is down".to_owned()));
                }
                self.objects.lock().unwrap().insert(key.to_owned(), body);
                Ok(())
            })
        }

        fn get<'a>(&'a self, key: &'a str) -> StorageFuture<'a, Vec<u8>> {
            Box::pin(async move {
                self.grant.check(key, false)?;
                self.objects.lock().unwrap().get(key).cloned().ok_or_else(|| StorageError::NotFound(key.to_owned()))
            })
        }

        fn list<'a>(&'a self, prefix: &'a str) -> StorageFuture<'a, Vec<String>> {
            Box::pin(async move {
                self.grant.check(prefix, false)?;
                Ok(self.objects.lock().unwrap().keys().filter(|key| key.starts_with(prefix)).cloned().collect())
            })
        }

        fn put_file<'a>(&'a self, key: &'a str, file: std::fs::File) -> StorageFuture<'a, super::Uploaded> {
            Box::pin(async move {
                let body = tokio::task::spawn_blocking(move || {
                    use std::io::Read as _;
                    let mut body = Vec::new();
                    (&file).read_to_end(&mut body).map(|_| body)
                })
                .await
                .map_err(|e| StorageError::Failed(e.to_string()))?
                .map_err(|e| StorageError::Failed(e.to_string()))?;
                let uploaded = super::Uploaded {
                    size: body.len() as u64,
                    sha256: super::hex(&<sha2::Sha256 as sha2::Digest>::digest(&body)),
                };
                self.put(key, body).await?;
                Ok(uploaded)
            })
        }

        fn download<'a>(&'a self, key: &'a str, path: &'a Path) -> StorageFuture<'a, u64> {
            Box::pin(async move {
                let body = self.get(key).await?;
                if !self.download_takes.is_zero() {
                    tokio::time::sleep(self.download_takes).await;
                }
                tokio::fs::write(path, &body).await.map_err(|e| StorageError::Failed(e.to_string()))?;
                self.arrived.fetch_add(body.len() as u64, Ordering::SeqCst);
                Ok(body.len() as u64)
            })
        }

        fn fetch<'a>(&'a self, key: &'a str, length: u64) -> StorageFuture<'a, Option<Vec<u8>>> {
            Box::pin(async move {
                let body = self.get(key).await?;
                if !self.download_takes.is_zero() {
                    tokio::time::sleep(self.download_takes).await;
                }
                self.arrived.fetch_add(body.len() as u64, Ordering::SeqCst);
                Ok(Some(body).filter(|body| body.len() as u64 == length))
            })
        }

        fn arrived(&self) -> u64 {
            self.arrived.load(Ordering::SeqCst)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lease_clock::FakeLeaseClock;

    fn message(permission: StoragePermission, prefixes: &[&str]) -> StorageGrant {
        StorageGrant {
            endpoint: "http://localhost:9000".to_owned(),
            bucket: "idleo-test".to_owned(),
            access_key_id: "TESTACCESSKEY".to_owned(),
            secret_access_key: "test-secret-never-logged".to_owned(),
            session_token: "test-token-never-logged".to_owned(),
            prefixes: prefixes.iter().map(|&p| p.to_owned()).collect(),
            permission: permission.into(),
            expires_in: Some(prost_types::Duration { seconds: 3600, nanos: 0 }),
        }
    }

    const ATTEMPT: &str = "sessions/0190f3a2-0000-7000-8000-000000000000/attempt-2/";
    const INPUT: &str = "sessions/0190f3a2-0000-7000-8000-000000000000/input/";

    #[test]
    fn a_read_write_grant_writes_only_under_its_prefixes() {
        let grant = Grant::from_message(&message(StoragePermission::ReadWrite, &[ATTEMPT]), Duration::ZERO).unwrap();
        assert_eq!(grant.check(&format!("{ATTEMPT}checkpoints/00000001/state.json"), true), Ok(()));
        assert!(grant.check(&format!("{INPUT}data.txt"), true).is_err(), "the input");
        assert!(
            grant.check("sessions/0190f3a2-0000-7000-8000-000000000000/attempt-1/outputs/x", true).is_err(),
            "another attempt"
        );
        assert!(grant.check(&format!("{ATTEMPT}../attempt-1/x"), true).is_err(), "climbing out");
        assert!(grant.check(ATTEMPT.trim_end_matches('/'), true).is_err(), "the prefix itself");
    }

    #[test]
    fn a_read_only_grant_never_writes() {
        let grant = Grant::from_message(&message(StoragePermission::ReadOnly, &[INPUT]), Duration::ZERO).unwrap();
        assert_eq!(grant.check(&format!("{INPUT}data.txt"), false), Ok(()));
        assert!(matches!(grant.check(&format!("{INPUT}data.txt"), true), Err(StorageError::OutOfScope(_))));
    }

    #[test]
    fn a_grant_expires_on_the_lease_clock() {
        let clock = FakeLeaseClock::default();
        clock.advance(Duration::from_secs(100));
        let grant = Grant::from_message(&message(StoragePermission::ReadWrite, &[ATTEMPT]), clock.now()).unwrap();
        assert_eq!(grant.live(&clock), Ok(()));
        clock.advance(Duration::from_secs(3600));
        assert_eq!(grant.live(&clock), Err(StorageError::Expired));
    }

    #[test]
    fn invalid_grants_are_refused_without_naming_secrets() {
        let cases = [
            StorageGrant { endpoint: "ftp://x".to_owned(), ..message(StoragePermission::ReadWrite, &[ATTEMPT]) },
            StorageGrant { session_token: String::new(), ..message(StoragePermission::ReadWrite, &[ATTEMPT]) },
            message(StoragePermission::Unspecified, &[ATTEMPT]),
            message(StoragePermission::ReadWrite, &[]),
            message(StoragePermission::ReadWrite, &["sessions/no-slash"]),
            StorageGrant { expires_in: None, ..message(StoragePermission::ReadWrite, &[ATTEMPT]) },
        ];
        for case in cases {
            let error = Grant::from_message(&case, Duration::ZERO).unwrap_err();
            assert!(!error.contains("never-logged"), "{error}");
        }
    }

    #[test]
    fn debug_output_leaves_the_secrets_out() {
        let grant = Grant::from_message(&message(StoragePermission::ReadWrite, &[ATTEMPT]), Duration::ZERO).unwrap();
        let printed = format!("{grant:?}");
        assert!(printed.contains(ATTEMPT));
        assert!(!printed.contains("never-logged") && !printed.contains("TESTACCESSKEY"), "{printed}");
    }

    #[tokio::test]
    async fn refreshed_credentials_replace_an_expired_grant_in_place() {
        let clock = Arc::new(FakeLeaseClock::default());
        let with_token = |token: &str| StorageGrant {
            endpoint: "http://127.0.0.1:9".to_owned(),
            session_token: token.to_owned(),
            expires_in: Some(prost_types::Duration { seconds: 60, nanos: 0 }),
            ..message(StoragePermission::ReadWrite, &[ATTEMPT])
        };
        let first = Grant::from_message(&with_token("first-token"), clock.now()).unwrap();
        let store = S3Store::new(first, http_client().unwrap(), Arc::clone(&clock) as Arc<dyn LeaseClock>).unwrap();
        let key = format!("{ATTEMPT}checkpoints/00000001/state.json");

        clock.advance(Duration::from_secs(61));
        assert_eq!(store.put(&key, b"x".to_vec()).await, Err(StorageError::Expired));

        store.replace(Grant::from_message(&with_token("second-token"), clock.now()).unwrap()).unwrap();
        // Past the grant check now; the closed port refuses the connection.
        assert!(matches!(store.put(&key, b"x".to_vec()).await, Err(StorageError::Failed(_))));
        let other = Grant::from_message(&message(StoragePermission::ReadOnly, &[ATTEMPT]), clock.now()).unwrap();
        assert!(store.replace(other).is_err(), "a different permission");
    }

    #[test]
    fn the_http_client_builds() {
        assert!(http_client().is_ok());
    }

    fn store_at(endpoint: &str, part_bytes: usize) -> S3Store {
        let grant = StorageGrant { endpoint: endpoint.to_owned(), ..message(StoragePermission::ReadWrite, &[ATTEMPT]) };
        let clock = Arc::new(FakeLeaseClock::default());
        S3Store::new(Grant::from_message(&grant, clock.now()).unwrap(), http_client().unwrap(), clock)
            .unwrap()
            .tuned(part_bytes, Duration::from_millis(5))
    }

    fn file_of(size: usize) -> (tempfile::TempDir, std::path::PathBuf, Vec<u8>) {
        let folder = tempfile::tempdir().unwrap();
        let path = folder.path().join("big.bin");
        let bytes: Vec<u8> = (0..size).map(|i| u8::try_from((i * 31 + i / 251) % 256).unwrap()).collect();
        std::fs::write(&path, &bytes).unwrap();
        (folder, path, bytes)
    }

    fn sha256_of(bytes: &[u8]) -> String {
        hex(&Sha256::digest(bytes))
    }

    #[tokio::test]
    async fn a_file_bigger_than_a_part_goes_up_in_parts_with_a_part_retried_and_its_hash_recorded() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        let store = store_at(&endpoint, 1_000_000);
        let (_folder, path, bytes) = file_of(2_500_000);
        state.lock().unwrap().refuse.insert(2, 1);
        let key = format!("{ATTEMPT}checkpoints/00000001/model.bin");

        let uploaded = store.put_file(&key, std::fs::File::open(&path).unwrap()).await.unwrap();

        assert_eq!(uploaded, Uploaded { size: 2_500_000, sha256: sha256_of(&bytes) });
        let state = state.lock().unwrap();
        assert_eq!(state.started, 1);
        assert_eq!(state.part_requests, [1, 2, 2, 3], "part 2 was refused once and tried again");
        let assembled: Vec<u8> = state.parts.values().flatten().copied().collect();
        assert_eq!(assembled, bytes, "the parts, in order, are the file");
        assert_eq!(state.parts[&1].len(), 1_000_000);
        assert_eq!(state.parts[&3].len(), 500_000);
        let complete = state.completed_with.as_deref().unwrap();
        assert!(
            complete.find("etag-1").unwrap() < complete.find("etag-2").unwrap()
                && complete.find("etag-2").unwrap() < complete.find("etag-3").unwrap(),
            "{complete}"
        );
        assert!(!state.aborted);
    }

    /// Grants last 15 minutes and are refreshed after half of that (ADR 0090), so an upload longer than one grant starts
    /// under one key and ends under another. Here part 2 arrives at minute 8, a fresh grant with it, and part 3 is sent
    /// at minute 16, when the first grant is over.
    #[tokio::test]
    async fn an_upload_longer_than_its_grant_goes_on_with_the_refreshed_one() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        let clock = Arc::new(FakeLeaseClock::default());
        let quarter_hour = |token: &str| StorageGrant {
            endpoint: endpoint.clone(),
            session_token: token.to_owned(),
            expires_in: Some(prost_types::Duration { seconds: 900, nanos: 0 }),
            ..message(StoragePermission::ReadWrite, &[ATTEMPT])
        };
        let first = Grant::from_message(&quarter_hour("first-token"), clock.now()).unwrap();
        let store = Arc::new(
            S3Store::new(first, http_client().unwrap(), Arc::clone(&clock) as Arc<dyn LeaseClock>)
                .unwrap()
                .tuned(1_000_000, Duration::from_millis(5)),
        );
        {
            let (store, clock) = (Arc::clone(&store), Arc::clone(&clock));
            let refreshed = quarter_hour("second-token");
            state.lock().unwrap().when_part.insert(
                2,
                Box::new(move || {
                    clock.advance(Duration::from_mins(8));
                    store.replace(Grant::from_message(&refreshed, clock.now()).unwrap()).unwrap();
                    clock.advance(Duration::from_mins(8));
                }),
            );
        }
        let (_folder, path, bytes) = file_of(3_500_000);

        let uploaded =
            store.put_file(&format!("{ATTEMPT}outputs/model.bin"), std::fs::File::open(&path).unwrap()).await.unwrap();

        assert_eq!(uploaded.sha256, sha256_of(&bytes));
        let state = state.lock().unwrap();
        assert_eq!(state.started, 1, "one upload, never started again");
        assert_eq!(state.objects[&format!("{ATTEMPT}outputs/model.bin")], bytes);
        // The start and parts 1 and 2 with the first key; parts 3 and 4 and the end with the second.
        let expected = ["first-token", "first-token", "first-token", "second-token", "second-token", "second-token"];
        assert_eq!(state.tokens, expected);
    }

    /// Storage refuses what's signed for another hour than its own, so a laptop whose clock is wrong would run a renter's
    /// job, be paid its minutes, and lose everything the job made.
    #[tokio::test]
    async fn a_laptop_whose_clock_is_hours_wrong_still_reads_and_writes() {
        for hours in [-7, 5] {
            let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
            state.lock().unwrap().ahead_seconds = hours * 3600;
            let store = store_at(&endpoint, 1_000_000);
            let log = format!("{ATTEMPT}logs/00000001.jsonl");

            store.put(&log, b"line".to_vec()).await.unwrap();
            assert_eq!(store.get(&log).await.unwrap(), b"line", "storage's clock {hours} hours from ours");
            assert_eq!(store.list(&format!("{ATTEMPT}logs/")).await.unwrap(), [log]);
            let (_folder, path, bytes) = file_of(2_500_000);
            let outputs = format!("{ATTEMPT}outputs/a.bin");
            store.put_file(&outputs, std::fs::File::open(&path).unwrap()).await.unwrap();
            assert_eq!(state.lock().unwrap().objects[&outputs], bytes);
            assert_eq!(state.lock().unwrap().refused_for_time, 1, "only the first request had to learn it");
        }
    }

    #[tokio::test]
    async fn a_clock_that_jumps_during_an_upload_doesnt_end_it() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        let store = store_at(&endpoint, 1_000_000);
        let (_folder, path, bytes) = file_of(3_500_000);
        let jumps = Arc::clone(&state);
        // Our clock jumping back three hours is, to a signature, storage's going forward by them.
        state.lock().unwrap().jump_after_part.insert(2, 3 * 3600);
        let outputs = format!("{ATTEMPT}outputs/a.bin");

        store.put_file(&outputs, std::fs::File::open(&path).unwrap()).await.unwrap();

        assert_eq!(jumps.lock().unwrap().objects[&outputs], bytes);
        assert_eq!(jumps.lock().unwrap().started, 1, "one upload, never started again");
    }

    #[tokio::test]
    async fn a_refusal_that_isnt_about_the_time_is_a_refusal_at_once() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        state.lock().unwrap().refuse_all = true;
        let store = store_at(&endpoint, 1_000_000);

        let refused = store.get(&format!("{ATTEMPT}logs/00000001.jsonl")).await;

        assert!(matches!(refused, Err(StorageError::Failed(_))), "{refused:?}");
        assert_eq!(state.lock().unwrap().requests, 1);
    }

    #[test]
    fn a_part_has_the_time_the_slowest_line_needs_and_less_when_there_is_little_left() {
        assert_eq!(time_to_send(0, None), Duration::from_secs(120));
        assert_eq!(time_to_send(PART_BYTES, None), Duration::from_secs(120 + 512));
        assert_eq!(time_to_send(PART_BYTES, Some(REQUEST_TIMEOUT)), Duration::from_secs(120));
    }

    #[tokio::test]
    async fn a_file_that_is_a_whole_number_of_parts_has_no_empty_last_part() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        let store = store_at(&endpoint, 1_000_000);
        let (_folder, path, bytes) = file_of(2_000_000);

        let uploaded =
            store.put_file(&format!("{ATTEMPT}outputs/a.bin"), std::fs::File::open(&path).unwrap()).await.unwrap();

        assert_eq!(uploaded.sha256, sha256_of(&bytes));
        assert_eq!(state.lock().unwrap().part_requests, [1, 2]);
    }

    #[tokio::test]
    async fn a_file_no_bigger_than_a_part_is_one_request_and_an_empty_file_is_an_empty_object() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        let store = store_at(&endpoint, 1_000_000);
        let (_folder, path, bytes) = file_of(1_000_000);
        let uploaded =
            store.put_file(&format!("{ATTEMPT}outputs/a.bin"), std::fs::File::open(&path).unwrap()).await.unwrap();
        assert_eq!(uploaded, Uploaded { size: 1_000_000, sha256: sha256_of(&bytes) });
        assert_eq!(state.lock().unwrap().objects.get(&format!("{ATTEMPT}outputs/a.bin")), Some(&bytes));
        assert_eq!(state.lock().unwrap().started, 0, "no multipart upload for one part");

        let (_folder, empty, _) = file_of(0);
        let uploaded =
            store.put_file(&format!("{ATTEMPT}outputs/empty"), std::fs::File::open(&empty).unwrap()).await.unwrap();
        assert_eq!(uploaded, Uploaded { size: 0, sha256: sha256_of(b"") });
        assert_eq!(state.lock().unwrap().objects.get(&format!("{ATTEMPT}outputs/empty")), Some(&Vec::new()));
    }

    #[tokio::test]
    async fn a_part_that_keeps_failing_fails_the_upload_and_gives_up_the_parts() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        let store = store_at(&endpoint, 1_000_000);
        let (_folder, path, _) = file_of(2_500_000);
        state.lock().unwrap().refuse.insert(2, u32::MAX);

        let error =
            store.put_file(&format!("{ATTEMPT}outputs/a.bin"), std::fs::File::open(&path).unwrap()).await.unwrap_err();

        assert!(matches!(error, StorageError::Failed(_)), "{error}");
        let state = state.lock().unwrap();
        assert_eq!(state.part_requests, [1, 2, 2, 2], "three tries, then it stops");
        assert!(state.aborted && state.completed_with.is_none());
    }

    #[tokio::test]
    async fn a_file_is_never_uploaded_outside_the_grant() {
        let crate::fakes3::FakeS3 { endpoint, state, .. } = crate::fakes3::FakeS3::start().await;
        let store = store_at(&endpoint, 1_000_000);
        let (_folder, path, _) = file_of(10);

        let error =
            store.put_file(&format!("{INPUT}stolen.bin"), std::fs::File::open(&path).unwrap()).await.unwrap_err();

        assert!(matches!(error, StorageError::OutOfScope(_)));
        assert!(state.lock().unwrap().objects.is_empty());
    }
}
