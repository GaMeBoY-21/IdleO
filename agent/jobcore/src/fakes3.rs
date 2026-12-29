//! A small S3 server on a local port, for testing what talks to storage without MinIO: single puts and gets, listings,
//! and the multipart calls (which it can be told to fail). Gets take a `Range` and an `If-Match` as S3 does, and can be
//! slowed, cut off, left hanging or answered wrongly, for testing a download on a bad line. It checks no signatures,
//! only the time they were made for, by a clock of its own; the grants' own scope checks are what's under test. Objects
//! are by key, without the bucket.

use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::sync::{Arc, Mutex};

use jiff::{SignedDuration, Timestamp};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;

/// Something done to the stored objects while a request waits for its answer.
pub type Meanwhile = Box<dyn FnOnce(&mut BTreeMap<String, Vec<u8>>) + Send>;

/// What the server holds, and what it has been asked.
#[derive(Default)]
pub struct State {
    /// Every finished object, by key.
    pub objects: BTreeMap<String, Vec<u8>>,
    /// How many multipart uploads were started.
    pub started: u32,
    /// The parts of the latest upload, by number.
    pub parts: BTreeMap<u16, Vec<u8>>,
    /// Every part request that arrived, refused or not.
    pub part_requests: Vec<u16>,
    /// Part number -> how many of its requests are refused before one is taken.
    pub refuse: BTreeMap<u16, u32>,
    /// The body of the last completion request.
    pub completed_with: Option<String>,
    /// Whether an upload was aborted.
    pub aborted: bool,
    /// The session token every request that wrote something was signed with, in order.
    pub tokens: Vec<String>,
    /// Part number -> what happens, once, as soon as that part has arrived and before it's answered.
    pub when_part: BTreeMap<u16, Box<dyn FnOnce() + Send>>,
    /// How far the server's clock is ahead of this machine's, in seconds.
    pub ahead_seconds: i64,
    /// Part number -> how far the server's clock goes forward, once, when that part has been taken.
    pub jump_after_part: BTreeMap<u16, i64>,
    /// Requests refused for the time they were signed for.
    pub refused_for_time: u32,
    /// Refuses everything, whatever its time.
    pub refuse_all: bool,
    /// Every request that arrived.
    pub requests: u32,
    upload_key: Option<String>,
    /// Every get of an object, in the order they arrived: the range asked for, if one was, and its session token.
    pub gets: Vec<(Option<(u64, u64)>, String)>,
    /// Bytes of objects sent in answer to gets.
    pub served: u64,
    /// The most gets ever being answered at once.
    pub most_at_once: u32,
    at_once: u32,
    /// How many bytes a second each get is answered at; none is as fast as it goes.
    pub pace: Option<u64>,
    /// First byte asked for -> the connection is closed after this many bytes of the answer, once.
    pub cut: BTreeMap<u64, usize>,
    /// First byte asked for -> the answer stops after this many bytes and the connection stays open, once.
    pub hang: BTreeMap<u64, usize>,
    /// First byte asked for -> how many gets for it are refused before one is answered.
    pub refuse_gets: BTreeMap<u64, u32>,
    /// First byte asked for -> what happens, once, before that get is answered.
    pub when_get: BTreeMap<u64, Meanwhile>,
    /// How a ranged get is answered wrongly.
    pub wrong: Option<Wrong>,
}

/// A way of answering a ranged get that isn't what was asked for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Wrong {
    /// The whole object, as a server that ignores `Range` does.
    Whole,
    /// A `206` for less than was asked, saying so.
    ShorterRange,
    /// A `206` that says it's the range asked for, and ends early.
    ShortBody,
}

/// How an answer's body is sent.
#[derive(Default)]
struct Delivery {
    pace: Option<u64>,
    cut: Option<usize>,
    hang: Option<usize>,
    /// Counted as served.
    object: bool,
}

impl State {
    /// The answer to a get of `key`, with its `Range` and `If-Match` if it has them.
    fn get(
        &mut self,
        key: &str,
        range: Option<(u64, u64)>,
        if_match: Option<&str>,
        token: String,
    ) -> (u16, String, Vec<u8>, Delivery) {
        self.gets.push((range, token));
        let first = range.map_or(0, |(first, _)| first);
        if let Some(happens) = self.when_get.remove(&first) {
            happens(&mut self.objects);
        }
        let error = |status, code: &str| {
            (status, String::new(), format!("<Error><Code>{code}</Code></Error>").into_bytes(), Delivery::default())
        };
        if let Some(left) = self.refuse_gets.get_mut(&first).filter(|left| **left > 0) {
            *left -= 1;
            return error(500, "InternalError");
        }
        let Some(object) = self.objects.get(key) else { return error(404, "NoSuchKey") };
        let etag = etag(object);
        if if_match.is_some_and(|wanted| wanted != etag) {
            return error(412, "PreconditionFailed");
        }
        let delivery =
            Delivery { pace: self.pace, cut: self.cut.remove(&first), hang: self.hang.remove(&first), object: true };
        let size = object.len() as u64;
        let tag = format!("ETag: {etag}\r\n");
        let Some((first, last)) = range.filter(|_| self.wrong != Some(Wrong::Whole)) else {
            return (200, tag, object.clone(), delivery);
        };
        if first >= size {
            return (416, format!("Content-Range: bytes */{size}\r\n"), Vec::new(), Delivery::default());
        }
        let mut last = last.min(size - 1);
        if self.wrong == Some(Wrong::ShorterRange) {
            last = first + (last - first) / 2;
        }
        let slice = |to: u64| {
            object[usize::try_from(first).unwrap_or(usize::MAX)..=usize::try_from(to).unwrap_or(usize::MAX)].to_vec()
        };
        let body = if self.wrong == Some(Wrong::ShortBody) { slice(first + (last - first) / 2) } else { slice(last) };
        (206, format!("{tag}Content-Range: bytes {first}-{last}/{size}\r\n"), body, delivery)
    }
}

/// An object's `ETag`: the same bytes, the same tag.
fn etag(object: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    format!("\"{}\"", crate::storage::hex(&Sha256::digest(object)[..16]))
}

impl State {
    fn now(&self) -> Timestamp {
        Timestamp::now().saturating_add(SignedDuration::from_secs(self.ahead_seconds)).expect("a time")
    }

    /// Whether storage would take a request signed for `date` and good for `expires` seconds: not from the future (S3 allows
    /// 15 minutes), and not over.
    fn in_time(&self, date: &str, expires: i64) -> bool {
        let signed = jiff::civil::DateTime::strptime("%Y%m%dT%H%M%SZ", date)
            .and_then(|at| at.to_zoned(jiff::tz::TimeZone::UTC))
            .expect("a signature's date")
            .timestamp();
        let age = self.now().as_second() - signed.as_second();
        (-900..=expires).contains(&age)
    }
}

/// A running server.
pub struct FakeS3 {
    /// `http://127.0.0.1:<port>`.
    pub endpoint: String,
    /// The port, for composing another address for it.
    pub port: u16,
    /// Its state.
    pub state: Arc<Mutex<State>>,
}

fn decode(text: &str) -> String {
    let bytes = text.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if let (b'%', true, Ok(value)) =
            (bytes[i], i + 2 < bytes.len(), u8::from_str_radix(text.get(i + 1..i + 3).unwrap_or("zz"), 16))
        {
            out.push(value);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

impl FakeS3 {
    /// Starts a server on every interface, on a free port.
    ///
    /// # Panics
    /// If no port can be bound.
    pub async fn start() -> Self {
        let listener = TcpListener::bind("0.0.0.0:0").await.expect("a free port");
        let port = listener.local_addr().expect("an address").port();
        let state = Arc::new(Mutex::new(State::default()));
        let shared = Arc::clone(&state);
        tokio::spawn(async move {
            loop {
                let Ok((socket, _)) = listener.accept().await else { return };
                tokio::spawn(handle(socket, Arc::clone(&shared)));
            }
        });
        Self { endpoint: format!("http://127.0.0.1:{port}"), port, state }
    }
}

#[allow(clippy::too_many_lines)] // One request/response loop, clearer whole than split.
async fn handle(mut socket: tokio::net::TcpStream, state: Arc<Mutex<State>>) {
    let mut raw = Vec::new();
    let mut chunk = [0_u8; 16 * 1024];
    let (head_end, length) = loop {
        let read = socket.read(&mut chunk).await.unwrap_or(0);
        if read == 0 {
            return;
        }
        raw.extend_from_slice(&chunk[..read]);
        if let Some(end) = raw.windows(4).position(|w| w == b"\r\n\r\n") {
            let head = String::from_utf8_lossy(&raw[..end]).to_ascii_lowercase();
            let length = head
                .lines()
                .find_map(|line| line.strip_prefix("content-length: "))
                .and_then(|value| value.trim().parse::<usize>().ok())
                .unwrap_or(0);
            break (end + 4, length);
        }
    };
    while raw.len() < head_end + length {
        let read = socket.read(&mut chunk).await.unwrap_or(0);
        if read == 0 {
            return;
        }
        raw.extend_from_slice(&chunk[..read]);
    }
    let head = String::from_utf8_lossy(&raw[..head_end]).into_owned();
    let body = raw[head_end..head_end + length].to_vec();
    let method = head.split_whitespace().next().unwrap_or("").to_owned();
    let target = head.split_whitespace().nth(1).unwrap_or("/").to_owned();
    let (path, query) = target.split_once('?').unwrap_or((&target, ""));
    let key = decode(path.trim_start_matches('/').split_once('/').map_or("", |(_, key)| key));
    let param = |name: &str| query.split('&').find_map(|pair| pair.strip_prefix(&format!("{name}=")).map(decode));
    let header = |name: &str| {
        head.lines().find_map(|line| {
            let (given, value) = line.split_once(':')?;
            given.eq_ignore_ascii_case(name).then(|| value.trim().to_owned())
        })
    };
    let range = header("range").and_then(|value| {
        let (first, last) = value.strip_prefix("bytes=")?.split_once('-')?;
        Some((first.parse().ok()?, last.parse().ok()?))
    });
    let (status, extra, content, delivery) = {
        let mut state = state.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        state.requests += 1;
        let expires = param("X-Amz-Expires").and_then(|text| text.parse().ok()).unwrap_or(0);
        let in_time = param("X-Amz-Date").is_none_or(|date| state.in_time(&date, expires));
        if let ("POST" | "PUT", Some(token)) = (method.as_str(), param("X-Amz-Security-Token")) {
            state.tokens.push(token);
        }
        let date = state.now().strftime("Date: %a, %d %b %Y %H:%M:%S GMT\r\n").to_string();
        let mut delivery = Delivery::default();
        let (status, extra, content) = match method.as_str() {
            _ if state.refuse_all => (403, String::new(), b"<Error><Code>AccessDenied</Code></Error>".to_vec()),
            _ if !in_time => {
                state.refused_for_time += 1;
                (403, String::new(), b"<Error><Code>AccessDenied</Code></Error>".to_vec())
            }
            "POST" if query.contains("uploads") => {
                state.started += 1;
                state.parts.clear();
                state.upload_key = Some(key.clone());
                (
                    200,
                    String::new(),
                    b"<InitiateMultipartUploadResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"><Bucket>b</Bucket><Key>k</Key><UploadId>up-1</UploadId></InitiateMultipartUploadResult>".to_vec(),
                )
            }
            "PUT" if param("partNumber").is_some() => {
                let number: u16 = param("partNumber").and_then(|n| n.parse().ok()).unwrap_or(0);
                state.part_requests.push(number);
                if let Some(happens) = state.when_part.remove(&number) {
                    happens();
                }
                match state.refuse.get_mut(&number) {
                    Some(left) if *left > 0 => {
                        *left -= 1;
                        (500, String::new(), Vec::new())
                    }
                    _ => {
                        state.parts.insert(number, body);
                        if let Some(jump) = state.jump_after_part.remove(&number) {
                            state.ahead_seconds += jump;
                        }
                        (200, format!("ETag: \"etag-{number}\"\r\n"), Vec::new())
                    }
                }
            }
            "POST" if query.contains("uploadId=") => {
                state.completed_with = Some(String::from_utf8_lossy(&body).into_owned());
                let assembled: Vec<u8> = state.parts.values().flatten().copied().collect();
                if let Some(target) = state.upload_key.clone() {
                    state.objects.insert(target, assembled);
                }
                (200, String::new(), b"<CompleteMultipartUploadResult/>".to_vec())
            }
            "DELETE" if query.contains("uploadId=") => {
                state.aborted = true;
                (204, String::new(), Vec::new())
            }
            "PUT" => {
                state.objects.insert(key, body);
                (200, String::new(), Vec::new())
            }
            "GET" if query.contains("list-type=2") => {
                let prefix = param("prefix").unwrap_or_default();
                let mut xml = String::from(
                    "<ListBucketResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"><IsTruncated>false</IsTruncated>",
                );
                for (name, object) in state.objects.iter().filter(|(name, _)| name.starts_with(&prefix)) {
                    let _ = write!(
                        xml,
                        "<Contents><Key>{name}</Key><LastModified>2026-01-01T00:00:00.000Z</LastModified><ETag>\"e\"</ETag><Size>{}</Size></Contents>",
                        object.len()
                    );
                }
                xml.push_str("</ListBucketResult>");
                (200, String::new(), xml.into_bytes())
            }
            "GET" => {
                let token = param("X-Amz-Security-Token").unwrap_or_default();
                let (status, extra, content, how) = state.get(&key, range, header("if-match").as_deref(), token);
                delivery = how;
                (status, extra, content)
            }
            _ => (400, String::new(), Vec::new()),
        };
        if delivery.object {
            state.at_once += 1;
            state.most_at_once = state.most_at_once.max(state.at_once);
        }
        (status, date + &extra, content, delivery)
    };
    let reply = format!("HTTP/1.1 {status} X\r\n{extra}Content-Length: {}\r\nConnection: close\r\n\r\n", content.len());
    let _ = socket.write_all(reply.as_bytes()).await;
    send(&mut socket, &content, &delivery, &state).await;
    if delivery.hang.is_some() {
        // Left open until the other end gives up on it.
        let _ = socket.read(&mut chunk).await;
    }
    let _ = socket.shutdown().await;
    if delivery.object {
        state.lock().unwrap_or_else(std::sync::PoisonError::into_inner).at_once -= 1;
    }
}

/// Writes an answer's body as fast, and as far, as `delivery` says.
async fn send(socket: &mut tokio::net::TcpStream, content: &[u8], delivery: &Delivery, state: &Mutex<State>) {
    let most = delivery.cut.or(delivery.hang).map_or(content.len(), |most| most.min(content.len()));
    let step = delivery.pace.map_or(64 * 1024, |pace| usize::try_from(pace / 20).unwrap_or(usize::MAX).max(1));
    for piece in content[..most].chunks(step) {
        // Before the piece, never after: whoever has the last byte mustn't still be counted as under way.
        if delivery.pace.is_some() {
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }
        if socket.write_all(piece).await.is_err() {
            return;
        }
        if delivery.object {
            state.lock().unwrap_or_else(std::sync::PoisonError::into_inner).served += piece.len() as u64;
        }
    }
}
