//! The sessions the runner holds, and the life of one attempt (ADR 0035).
//!
//! An attempt goes: check the sandbox's rules, pull the image if it isn't there, make the scratch disk, stage the inputs
//! and the checkpoint to resume from into it, start the container, and then watch it: a log pump turns its output into
//! the renter's live log, a sweeper uploads each checkpoint the job finishes, and a loop enforces the stop, the lease and
//! `max_runtime`. When the job exits its outputs go up (what there is of them, if it failed), the logs are flushed, the container and the scratch disk are
//! deleted whatever happened, and only then is the end reported, so an `Exited` event always comes after everything the
//! attempt will ever upload.
//!
//! **Stopping.** SIGTERM, then the job has the grace the agent gave (0 kills it at once) to save a checkpoint and exit;
//! the sweeper uploads what it finishes meanwhile; then SIGKILL, a last sweep of what's finished, and `Stopped`. When the
//! session ends with the stop, what's in the job's outputs folder is saved first, while the lease lasts (ADR 0091).
//! **The lease.** The agent renews it every 30 s ([`Registry::lease`]); with nobody renewing, the attempt is killed when
//! it lapses, even if the agent is gone, and ends `lease_expired`. **`max_runtime`** is enforced here too.
//!
//! The events are hints: the truth is [`Registry::list`], which also holds how an attempt ended until the agent says
//! [`Registry::forget`], so an agent that restarts finds what happened while it was away.

use std::collections::{BTreeMap, HashSet};
use std::net::Ipv4Addr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

use agent_proto::v1::InputRef;
use jobcore::lease_clock::LeaseClock;
use jobcore::logs::{self, LogEvent, LogWriter};
use jobcore::protocol::{
    AgentNotes, Answer, Check, Ended, Event, Failure, Frame, HelloAnswer, InputPieces, Outcome, Phase, Refresh,
    SAVE_OUTPUTS_FOR, SessionInfo, Start, code,
};
use jobcore::staging;
use jobcore::storage::ObjectStore;
use tokio::sync::{broadcast, watch};

use crate::abuse;
use crate::container::{self, Plan};
use crate::machine::{Container, Machine, Progress, Scratch, StartError, Stream};
use crate::safefs::Tree;
use crate::secrets::{self, Mask};
use crate::storage::{Opened, Refresher, Storage};
use crate::uploads::{self, Checkpoints};

/// How often an attempt looks at its stop, its lease and its time.
pub const TICK: Duration = Duration::from_secs(1);
/// The longest line of a job's output kept whole; a longer one is cut into lines of this size.
const MAX_LINE: usize = 16 * 1024;
/// How long the log pump has to drain a job's last output once it has exited.
const DRAIN: Duration = Duration::from_secs(3);
/// How long before the lease ends an attempt stops saving, so that its log and its end are still told in time.
const LEASE_MARGIN: Duration = Duration::from_secs(10);
/// The file in the job's work folder that asks it for a checkpoint now, without stopping it: there while the lease is nearly
/// over, gone once it's renewed. The job is told its path as `SESSION_SAVE_NOW_FILE`.
pub const SAVE_NOW_FILE: &str = "_save_now";

/// How much of a lease is left when the job is asked for a checkpoint: three eighths, after renewals have stopped coming
/// for more than two of them.
fn ask_to_save_at(lease: Duration) -> Duration {
    lease * 3 / 8
}
/// Below this much free space on the scratch disk, a job that failed is said to have filled it.
const FULL_BELOW: u64 = 1024 * 1024;

/// Everything the runner holds.
pub struct Registry {
    machine: Arc<dyn Machine>,
    storage: Arc<dyn Storage>,
    clock: Arc<dyn LeaseClock>,
    tick: Duration,
    entries: Mutex<BTreeMap<(String, i32), Arc<Entry>>>,
    events: broadcast::Sender<String>,
    /// Goes up when downloads are to stop.
    pulls: watch::Sender<u64>,
    /// Turned true to end a speed measurement under way.
    speed_stop: watch::Sender<bool>,
}

/// One attempt as the runner holds it.
pub struct Entry {
    session: String,
    attempt: i32,
    state: Mutex<State>,
    stop: watch::Sender<Option<Asked>>,
    refresh: Mutex<Option<Refresher>>,
    /// The pieces of its inputs known to be in storage (ADR 0104).
    arrivals: staging::Arrivals,
}

struct State {
    phase: Phase,
    ended: Option<Ended>,
    latest_checkpoint_seq: i32,
    latest_log_seq: i32,
    running_since: Option<Duration>,
    lease_deadline: Duration,
    /// When `max_runtime` ends the job; none until it runs, so getting it ready is nobody's time.
    runtime_deadline: Option<Duration>,
    /// `max_runtime`, for what an attempt that isn't running yet has left of it: all of it.
    max_runtime: Duration,
    agent: AgentNotes,
}

/// The pieces a start names, to begin with.
fn arrivals(pieces: &[InputPieces]) -> staging::Arrivals {
    let arrivals = staging::Arrivals::default();
    arrivals.add(&pieces.iter().map(Into::into).collect::<Vec<_>>());
    arrivals
}

impl Entry {
    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

/// Reports an attempt's events: records them in its entry, then tells whoever's listening.
#[derive(Clone)]
struct Emitter {
    entry: Arc<Entry>,
    events: broadcast::Sender<String>,
}

impl Emitter {
    fn send(&self, event: Event) {
        let _ = self.events.send(Frame::event(&self.entry.session, self.entry.attempt, event));
    }

    fn phase(&self, phase: Phase) {
        self.entry.state().phase = phase;
        self.send(Event::State { phase });
    }

    fn checkpoint(&self, seq: i32) {
        {
            let mut state = self.entry.state();
            state.latest_checkpoint_seq = state.latest_checkpoint_seq.max(seq);
        }
        self.send(Event::Checkpoint { seq });
    }

    fn logs(&self, event: LogEvent) {
        let (seq, flushed) = match event {
            LogEvent::Uploaded(seq) => (seq, false),
            LogEvent::Flushed(seq) => (seq, true),
        };
        {
            let mut state = self.entry.state();
            state.latest_log_seq = state.latest_log_seq.max(seq);
        }
        self.send(Event::Logs { latest_seq: seq, flushed });
    }
}

/// A stop as the agent asked for it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Asked {
    grace_secs: u32,
    /// Whether what's in the outputs folder is saved: the session ends with this stop.
    save_outputs: bool,
}

/// Why an attempt was interrupted.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Interrupt {
    Stop(Asked),
    LeaseLapsed,
    TimedOut,
    /// The runner stopped the job for software no renter may run here (ADR 0038).
    Abuse,
}

/// Watches an attempt's stop, lease and time.
struct Watch {
    entry: Arc<Entry>,
    clock: Arc<dyn LeaseClock>,
    stop: watch::Receiver<Option<Asked>>,
    tick: Duration,
}

impl Watch {
    /// What's wrong now, if anything: the lease and the time first, since a stop only asks nicely.
    fn check(&self) -> Option<Interrupt> {
        let now = self.clock.now();
        let state = self.entry.state();
        if now >= state.lease_deadline {
            return Some(Interrupt::LeaseLapsed);
        }
        if state.runtime_deadline.is_some_and(|deadline| now >= deadline) {
            return Some(Interrupt::TimedOut);
        }
        drop(state);
        (*self.stop.borrow()).map(Interrupt::Stop)
    }

    async fn next(&mut self) -> Interrupt {
        loop {
            if let Some(interrupt) = self.check() {
                return interrupt;
            }
            tokio::select! {
                _ = self.stop.changed() => {}
                () = tokio::time::sleep(self.tick) => {}
            }
        }
    }

    /// The next lease lapse or time-out, ignoring a stop: for an attempt that's already stopping.
    async fn next_lapse(&mut self) -> Interrupt {
        loop {
            if let Some(lapse @ (Interrupt::LeaseLapsed | Interrupt::TimedOut)) = self.check() {
                return lapse;
            }
            tokio::time::sleep(self.tick).await;
        }
    }

    /// Returns when an attempt whose job is over must stop saving: [`SAVE_OUTPUTS_FOR`] from now, just before its lease ends,
    /// or once it's told to stop without saving (its owner is back), so that how it ended is told before the agent gives up
    /// on it and the session starts again elsewhere.
    async fn saving_ends(&self) {
        let until = self.clock.now() + SAVE_OUTPUTS_FOR;
        loop {
            let now = self.clock.now();
            let told_to_stop = self.stop.borrow().is_some_and(|asked| !asked.save_outputs);
            if told_to_stop || now >= until || now + LEASE_MARGIN >= self.entry.state().lease_deadline {
                return;
            }
            tokio::time::sleep(self.tick).await;
        }
    }

    /// Runs `step`, unless an interrupt comes first.
    async fn guard<T>(&mut self, step: impl std::future::Future<Output = T>) -> Result<T, Interrupt> {
        tokio::select! {
            value = step => Ok(value),
            interrupt = self.next() => Err(interrupt),
        }
    }
}

fn failed(code: &str, message: impl Into<String>) -> Ended {
    Ended::Failed { code: code.to_owned(), message: message.into(), exit_code: None }
}

fn interrupted(interrupt: Interrupt) -> Ended {
    match interrupt {
        Interrupt::Stop(_) => Ended::Stopped,
        Interrupt::LeaseLapsed => failed(code::LEASE_EXPIRED, "the lease ran out before it was renewed"),
        Interrupt::TimedOut => failed(code::TIMED_OUT, "the job ran past its maximum runtime"),
        Interrupt::Abuse => failed(code::ABUSE_STOPPED, "the job ran software that isn't allowed on IdleO"),
    }
}

impl Registry {
    /// A registry over `machine`, with storage from `storage`.
    #[must_use]
    pub fn new(machine: Arc<dyn Machine>, storage: Arc<dyn Storage>, clock: Arc<dyn LeaseClock>) -> Arc<Self> {
        Self::with_tick(machine, storage, clock, TICK)
    }

    /// The same, looking at stops, leases and times every `tick`.
    #[must_use]
    pub fn with_tick(
        machine: Arc<dyn Machine>,
        storage: Arc<dyn Storage>,
        clock: Arc<dyn LeaseClock>,
        tick: Duration,
    ) -> Arc<Self> {
        let (events, _) = broadcast::channel(4096);
        Arc::new(Self {
            machine,
            storage,
            clock,
            tick,
            entries: Mutex::new(BTreeMap::new()),
            events,
            pulls: watch::channel(0).0,
            speed_stop: watch::channel(false).0,
        })
    }

    /// Every event from now on, as lines, for a connection to forward.
    #[must_use]
    pub fn subscribe(&self) -> broadcast::Receiver<String> {
        self.events.subscribe()
    }

    fn entries(&self) -> MutexGuard<'_, BTreeMap<(String, i32), Arc<Entry>>> {
        self.entries.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn entry(&self, session: &str, attempt: i32) -> Result<Arc<Entry>, Failure> {
        self.entries()
            .get(&(session.to_owned(), attempt))
            .cloned()
            .ok_or_else(|| Failure::new(code::BAD_REQUEST, "no such session here"))
    }

    /// Who the runner is.
    pub async fn hello(&self) -> HelloAnswer {
        self.machine.hello().await
    }

    /// Every attempt held, and where each stands.
    #[must_use]
    pub fn list(&self) -> Vec<SessionInfo> {
        let now = self.clock.now();
        self.entries()
            .values()
            .map(|entry| {
                let state = entry.state();
                SessionInfo {
                    session: entry.session.clone(),
                    attempt: entry.attempt,
                    phase: state.phase,
                    ended: state.ended.clone(),
                    latest_checkpoint_seq: state.latest_checkpoint_seq,
                    latest_log_seq: state.latest_log_seq,
                    running_for_secs: state.running_since.map_or(0, |since| now.saturating_sub(since).as_secs()),
                    lease_remaining_secs: state.lease_deadline.saturating_sub(now).as_secs(),
                    runtime_remaining_secs: state
                        .runtime_deadline
                        .map_or(state.max_runtime, |deadline| deadline.saturating_sub(now))
                        .as_secs(),
                    agent: state.agent.clone(),
                }
            })
            .collect()
    }

    /// Starts an attempt. Answered at once; how it goes comes as events. A start for an attempt already held is answered
    /// the same and does nothing.
    ///
    /// # Errors
    /// If the request can't be acted on at all.
    pub fn start(self: &Arc<Self>, start: Start) -> Result<(), Failure> {
        secrets::check(&start.secrets).map_err(|why| Failure::new(code::BAD_REQUEST, why))?;
        if start.attempt <= 0
            || start.session.is_empty()
            || start.spec.max_runtime_secs == 0
            || start.lease_ttl_secs == 0
        {
            return Err(Failure::new(code::BAD_REQUEST, "the start lacks a session, an attempt, a runtime or a lease"));
        }
        // The GPU is the job's from now on.
        self.cancel_speed();
        let now = self.clock.now();
        let (stop, stop_rx) = watch::channel(None);
        let entry = Arc::new(Entry {
            session: start.session.clone(),
            attempt: start.attempt,
            state: Mutex::new(State {
                phase: Phase::Preparing,
                ended: None,
                latest_checkpoint_seq: 0,
                latest_log_seq: 0,
                running_since: None,
                lease_deadline: now + Duration::from_secs(u64::from(start.lease_ttl_secs)),
                runtime_deadline: None,
                max_runtime: Duration::from_secs(start.spec.max_runtime_secs),
                agent: start.agent.clone(),
            }),
            stop,
            refresh: Mutex::new(None),
            arrivals: arrivals(&start.pieces),
        });
        {
            let mut entries = self.entries();
            if entries.contains_key(&(start.session.clone(), start.attempt)) {
                return Ok(());
            }
            entries.insert((start.session.clone(), start.attempt), Arc::clone(&entry));
        }
        let registry = Arc::clone(self);
        tokio::spawn(async move {
            let emitter = Emitter { entry: Arc::clone(&entry), events: registry.events.clone() };
            let watch = Watch {
                entry: Arc::clone(&entry),
                clock: Arc::clone(&registry.clock),
                stop: stop_rx,
                tick: registry.tick,
            };
            let had_gpu = start.spec.gpu;
            let ended = registry.attempt(&entry, &emitter, watch, start).await;
            {
                let mut state = entry.state();
                state.phase = Phase::Ended;
                state.ended = Some(ended.clone());
            }
            emitter.send(Event::Exited { ended });
            // After the end is reported, so the time it takes is nobody's: not the renter's minute, nor the next one's.
            if had_gpu && let Err(why) = registry.machine.clear_gpu().await {
                tracing::warn!(%why, "the GPU's memory couldn't be cleared; no session starts until it is");
            }
        });
        Ok(())
    }

    /// Asks an attempt to stop: SIGTERM, then `grace_secs` to save and exit, then SIGKILL; then, with `save_outputs`, what's in
    /// its outputs folder is saved while the lease lasts. A repeated stop keeps the first's.
    ///
    /// # Errors
    /// If there's no such attempt.
    pub fn stop(&self, session: &str, attempt: i32, grace_secs: u32, save_outputs: bool) -> Result<(), Failure> {
        let entry = self.entry(session, attempt)?;
        entry.stop.send_if_modified(|stop| {
            let first = stop.is_none();
            if first {
                *stop = Some(Asked { grace_secs, save_outputs });
            }
            first
        });
        Ok(())
    }

    /// The lease was renewed: the attempt may run `ttl_secs` more. It never shortens.
    ///
    /// # Errors
    /// If there's no such attempt.
    pub fn lease(&self, session: &str, attempt: i32, ttl_secs: u32) -> Result<(), Failure> {
        let entry = self.entry(session, attempt)?;
        let until = self.clock.now() + Duration::from_secs(u64::from(ttl_secs));
        let mut state = entry.state();
        state.lease_deadline = state.lease_deadline.max(until);
        Ok(())
    }

    /// Fresh grants for a running attempt.
    ///
    /// # Errors
    /// If there's no such attempt, or the grants aren't for the same prefixes with the same permissions.
    pub fn refresh(&self, refresh: &Refresh) -> Result<(), Failure> {
        let entry = self.entry(&refresh.session, refresh.attempt)?;
        let guard = entry.refresh.lock().unwrap_or_else(PoisonError::into_inner);
        let Some(replace) = guard.as_ref() else {
            return Err(Failure::new(code::BAD_REQUEST, "that attempt isn't running"));
        };
        replace(&refresh.grants).map_err(|message| Failure::new(code::BAD_REQUEST, message))
    }

    /// More of an attempt's inputs are in storage: those it's staging are fetched as they're told. Told of an ended
    /// attempt, or again of a piece it has, nothing changes.
    ///
    /// # Errors
    /// If there's no such attempt.
    pub fn pieces(&self, session: &str, attempt: i32, files: &[InputPieces]) -> Result<(), Failure> {
        let entry = self.entry(session, attempt)?;
        entry.arrivals.add(&files.iter().map(Into::into).collect::<Vec<_>>());
        Ok(())
    }

    /// Deletes the record of an ended attempt.
    ///
    /// # Errors
    /// If it's still running, or there's no such attempt.
    pub fn forget(&self, session: &str, attempt: i32) -> Result<(), Failure> {
        let entry = self.entry(session, attempt)?;
        if entry.state().ended.is_none() {
            return Err(Failure::new(code::BAD_REQUEST, "that attempt is still running"));
        }
        self.entries().remove(&(session.to_owned(), attempt));
        Ok(())
    }

    /// Stops every download under way.
    pub fn cancel_pulls(&self) {
        self.pulls.send_modify(|generation| *generation += 1);
    }

    /// Downloads an image, reporting progress as events with no session. A [`Registry::cancel_pulls`] ends it.
    ///
    /// # Errors
    /// If the image isn't pinned by digest or can't be pulled.
    pub async fn pull(&self, image: &str) -> Result<(), Failure> {
        container::check_image(image).map_err(|r| Failure::new(code::IMAGE_PULL_FAILED, r.0))?;
        let events = self.events.clone();
        let named = image.to_owned();
        let progress: Progress = Arc::new(move |done, total| {
            let _ = events.send(Frame::event(
                "",
                0,
                Event::Pull { image: named.clone(), done_bytes: done, total_bytes: total },
            ));
        });
        let mut cancelled = self.pulls.subscribe();
        cancelled.mark_unchanged();
        tokio::select! {
            result = self.machine.ensure_image(image, progress, None) => {
                result.map_err(|why| Failure::new(code::IMAGE_PULL_FAILED, why))
            }
            _ = cancelled.changed() => Err(Failure::new(code::IMAGE_PULL_FAILED, "the download was stopped for a session that is starting")),
        }
    }

    /// How fast the GPU calculates in `image`. Only while no session runs: one that starts ends it.
    ///
    /// # Errors
    /// Why it wasn't measured.
    pub async fn measure_speed(&self, image: &str) -> Result<jobcore::protocol::GpuSpeed, Failure> {
        let refused = |why: String| Failure::new(code::BAD_REQUEST, why);
        container::check_image(image).map_err(|r| refused(r.0))?;
        // Listening first, so a session that starts between the two lines still ends it.
        self.speed_stop.send_replace(false);
        let stop = self.speed_stop.subscribe();
        if self.entries().values().any(|entry| entry.state().ended.is_none()) {
            return Err(refused("a session is running".to_owned()));
        }
        self.machine.measure_speed(image, stop).await.map_err(refused)
    }

    /// Ends a speed measurement under way.
    pub fn cancel_speed(&self) {
        self.speed_stop.send_replace(true);
    }

    /// The self-test's checks.
    pub async fn self_check(&self, cuda_image: Option<&str>, quick: bool) -> Vec<Check> {
        self.machine.self_check(cuda_image, quick).await
    }

    /// The answer to one request, as the reply the agent reads.
    pub async fn answer(self: &Arc<Self>, request: jobcore::protocol::Request) -> Outcome {
        use jobcore::protocol::Request;
        let done = |result: Result<(), Failure>| match result {
            Ok(()) => Outcome::Ok(Answer::Done),
            Err(failure) => Outcome::Err(failure),
        };
        match request {
            Request::Hello => Outcome::Ok(Answer::Hello(self.hello().await)),
            Request::List => Outcome::Ok(Answer::List { sessions: self.list() }),
            Request::Start(start) => done(self.start(*start)),
            Request::Pieces { session, attempt, files } => done(self.pieces(&session, attempt, &files)),
            Request::Stop { session, attempt, grace_secs, save_outputs } => {
                done(self.stop(&session, attempt, grace_secs, save_outputs))
            }
            Request::Lease { session, attempt, ttl_secs } => done(self.lease(&session, attempt, ttl_secs)),
            Request::Refresh(refresh) => done(self.refresh(&refresh)),
            Request::Pull { image } => done(self.pull(&image).await),
            Request::CancelPulls => {
                self.cancel_pulls();
                Outcome::Ok(Answer::Done)
            }
            Request::Forget { session, attempt } => done(self.forget(&session, attempt)),
            Request::SelfCheck { cuda_image, quick } => {
                Outcome::Ok(Answer::SelfCheck { checks: self.self_check(cuda_image.as_deref(), quick).await })
            }
            Request::MeasureSpeed { image } => match self.measure_speed(&image).await {
                Ok(speed) => Outcome::Ok(Answer::Speed(speed)),
                Err(failure) => Outcome::Err(failure),
            },
            Request::CancelSpeed => {
                self.cancel_speed();
                Outcome::Ok(Answer::Done)
            }
            Request::Blocklist { file, signature } => match self.machine.set_blocklist(&file, &signature) {
                Ok(version) => Outcome::Ok(Answer::Blocklist { version }),
                Err(why) => Outcome::Err(Failure::new(code::BAD_REQUEST, why)),
            },
        }
    }

    /// One attempt, start to end, cleaning up after itself whatever happens.
    async fn attempt(&self, entry: &Arc<Entry>, emitter: &Emitter, mut watch: Watch, start: Start) -> Ended {
        let opened = match self.storage.open(&start.grants) {
            Ok(opened) => opened,
            Err(why) => return failed(code::INVALID_INPUT, why),
        };
        let Opened { attempt: attempt_store, read: read_store, refresh } = opened;
        *entry.refresh.lock().unwrap_or_else(PoisonError::into_inner) = Some(refresh);
        let (finish, finished) = watch::channel(false);
        let sink_emitter = emitter.clone();
        let (log, sink) =
            logs::spawn(Arc::clone(&attempt_store), format!("{}logs/", start.attempt_prefix), finished, move |event| {
                sink_emitter.logs(event);
            });
        let mut held = Held::default();
        let ended =
            self.phases(emitter, &mut watch, &start, &attempt_store, read_store.as_ref(), &log, &mut held).await;
        if let Some(container) = held.container.take() {
            container.remove().await;
        }
        let _ = finish.send(true);
        let _ = sink.await;
        if let Some(scratch) = held.scratch.take() {
            self.machine.remove_scratch(&scratch).await;
        }
        if let Some(image) = held.own_image.take() {
            self.machine.remove_image(&image).await;
        }
        *entry.refresh.lock().unwrap_or_else(PoisonError::into_inner) = None;
        ended
    }

    /// Pulls the attempt's image. A renter's own image (ADR 0042) is pulled with its login, if it's private, its progress
    /// told as the session's own pull events against its checked size, and within its time limit, after which the attempt
    /// fails `image_pull_timed_out`, before minute 0.
    async fn pull_image(&self, emitter: &Emitter, start: &Start) -> Result<(), Ended> {
        let spec = &start.spec;
        let progress: Progress = if spec.own_image {
            let emitter = emitter.clone();
            let image = spec.image.clone();
            let total = spec.image_size_bytes;
            Arc::new(move |done, reported| {
                emitter.send(Event::Pull {
                    image: image.clone(),
                    done_bytes: done,
                    total_bytes: if total > 0 { total } else { reported },
                });
            })
        } else {
            Arc::new(|_, _| {})
        };
        let login = if spec.own_image { start.registry.as_ref() } else { None };
        let pulling = self.machine.ensure_image(&spec.image, progress, login);
        let result = if spec.own_image && spec.pull_timeout_secs > 0 {
            let limit = Duration::from_secs(spec.pull_timeout_secs);
            match tokio::time::timeout(limit, pulling).await {
                Ok(result) => result,
                Err(_) => {
                    return Err(failed(
                        code::IMAGE_PULL_TIMED_OUT,
                        format!("the image didn't finish downloading within {} minutes", limit.as_secs().div_ceil(60)),
                    ));
                }
            }
        } else {
            pulling.await
        };
        result.map_err(|why| failed(code::IMAGE_PULL_FAILED, why))
    }

    #[allow(clippy::too_many_arguments, clippy::too_many_lines)] // One attempt's whole context, and its phases in a straight line, each with its guard and timing in view.
    async fn phases(
        &self,
        emitter: &Emitter,
        watch: &mut Watch,
        start: &Start,
        attempt_store: &Arc<dyn ObjectStore>,
        read_store: Option<&Arc<dyn ObjectStore>>,
        log: &LogWriter,
        held: &mut Held,
    ) -> Ended {
        macro_rules! step {
            ($future:expr) => {
                match watch.guard($future).await {
                    Ok(value) => value,
                    Err(interrupt) => return interrupted(interrupt),
                }
            };
        }
        emitter.phase(Phase::Preparing);
        let began = std::time::Instant::now();
        let mut timings = Timings::default();
        if let Err(why) = self.machine.check_sandbox().await {
            return failed(code::SANDBOX_NOT_READY, why);
        }
        // With no blocklist whose signature verified, the runner would judge the session by nothing: no job starts, nothing is
        // pulled or made, and the renter isn't charged (the host's fault, ADR 0038).
        if self.machine.abuse_blocklist().version().is_empty() {
            return failed(code::SANDBOX_NOT_READY, "the runner holds no abuse blocklist whose signature verified yet");
        }
        // The GPU's memory is cleared when a session ends, once its end is reported; a start that comes sooner waits for it here,
        // before minute 0, and one after a failure tries again (ADR 0081).
        if start.spec.gpu {
            match self.machine.clear_gpu().await {
                Ok(Some(line)) => log.line(line),
                Ok(None) => {}
                Err(why) => {
                    return failed(code::SANDBOX_NOT_READY, format!("the GPU's memory couldn't be cleared: {why}"));
                }
            }
        }
        if self.machine.development() {
            // What the sessions before this one left in the distribution (nothing, if the runner cleans up after them), said in this
            // one's log, so a test that runs a session and then another can read it through the real path (hostile test 12).
            let left = self.machine.leftovers().await;
            log.line(if left.is_empty() {
                "idleo-runner (development): nothing is left from finished sessions".to_owned()
            } else {
                format!("idleo-runner (development): left from finished sessions: {}", left.join(", "))
            });
        }
        if let Err(refused) = container::check_image(&start.spec.image) {
            return failed(code::IMAGE_PULL_FAILED, refused.0);
        }
        let input_refs: Vec<InputRef> = start
            .inputs
            .iter()
            .map(|file| InputRef {
                prefix: file.prefix.clone(),
                name: file.name.clone(),
                size_bytes: file.size_bytes,
                slot: file.slot.clone(),
                piece_bytes: file.piece_bytes,
            })
            .collect();
        let read_grant = start
            .grants
            .read
            .as_ref()
            .and_then(|wire| jobcore::storage::Grant::from_message(&wire.to_message(), self.clock.now()).ok());
        let pieces: Vec<_> = start.pieces.iter().map(Into::into).collect();
        if let Err(why) = staging::check_covered(&input_refs, read_grant.as_ref())
            .and_then(|()| staging::check_pieces(&input_refs, &pieces, read_grant.as_ref()))
        {
            return failed(code::INVALID_INPUT, why);
        }
        if start.resume_from.as_ref().is_some_and(|from| from.prefix.is_empty() || from.seq <= 0)
            || (start.resume_from.is_some() && read_store.is_none())
        {
            return failed(code::INVALID_INPUT, "the checkpoint to resume from is invalid or has no read grant");
        }

        timings.sandbox = began.elapsed();
        let mark = std::time::Instant::now();
        if start.spec.own_image {
            // A renter's own image may hold their code, and the image store isn't encrypted: it goes when the attempt does,
            // whatever happens from here (ADR 0042).
            held.own_image = Some(start.spec.image.clone());
            if let Err(why) = self.machine.note_own_image(&start.spec.image) {
                return failed(code::SANDBOX_NOT_READY, why);
            }
        }
        let pulled = step!(self.pull_image(emitter, start));
        if let Err(ended) = pulled {
            return ended;
        }
        timings.image = mark.elapsed();
        let mark = std::time::Instant::now();
        let key = format!("{}-{}", start.session, start.attempt);
        let scratch = match step!(self.machine.make_scratch(&key, start.spec.scratch_mb)) {
            Ok(scratch) => held.scratch.insert(scratch).clone(),
            Err(why) => return failed(code::RUNNER_FAILED, why),
        };
        timings.scratch = mark.elapsed();
        let mark = std::time::Instant::now();

        // What the job needs on its disk. None of it is charged or counted against its maximum runtime, and it may take as
        // long as it keeps arriving (ADR 0097).
        let mut slots = Vec::new();
        let mut resume = None;
        if let Some(store) = read_store {
            let fetch = async {
                if !input_refs.is_empty() {
                    let staged =
                        staging::stage(Arc::clone(store), &input_refs, &emitter.entry.arrivals, &scratch.root, log)
                            .await;
                    match staged {
                        Ok(folders) => slots = folders.into_keys().collect(),
                        Err(why) => return Err(failed(why.code(), why.to_string())),
                    }
                }
                timings.staging = mark.elapsed();
                if let Some(from) = &start.resume_from {
                    match uploads::fetch_checkpoint(store.as_ref(), from, &scratch.resume).await {
                        Ok(bytes) => {
                            log.line(format!("resuming from checkpoint {} ({bytes} bytes)", from.seq));
                            resume = Some(scratch.resume.clone());
                        }
                        Err(uploads::FetchError::Damaged(why)) => {
                            log.line("the checkpoint is damaged in storage: IdleO carries on from the one before it");
                            return Err(failed("resume_checkpoint_damaged", why));
                        }
                        Err(uploads::FetchError::Unreachable(why)) => {
                            return Err(failed("resume_checkpoint_missing", why));
                        }
                    }
                }
                Ok(())
            };
            let report = |done_bytes| emitter.send(Event::Staged { done_bytes });
            if let Err(ended) = step!(staging::reporting(store.as_ref(), self.tick, report, fetch)) {
                return ended;
            }
        }
        timings.resume = mark.elapsed().saturating_sub(timings.staging);
        let mark = std::time::Instant::now();

        let plan = Plan {
            // The whole id: the first characters of a UUIDv7 are its time, the same for sessions made in one moment.
            name: format!("idleo-{}-{}", start.session, start.attempt),
            session: start.session.clone(),
            attempt: start.attempt,
            network: String::new(),
            dns: Ipv4Addr::UNSPECIFIED,
            spec: start.spec.clone(),
            work: scratch.work.clone(),
            input: scratch.input.clone(),
            resume,
            logs: scratch.logs(),
            upload_cap_kbps: start.upload_cap_kbps,
            slots,
            development: self.machine.hello().await.development,
            entrypoint: None,
            secrets: start.secrets.clone(),
        };
        // Not cut short by a stop or a lapse: a start dropped halfway would leave a container nothing holds, so nothing removes
        // it. The start is bounded by its own commands' time limits; the interrupt is honoured as soon as the container is held.
        let container = match self.machine.start_container(plan).await {
            Ok(container) => Arc::clone(held.container.insert(container)),
            Err(StartError::SandboxNotReady(why)) => return failed(code::SANDBOX_NOT_READY, why),
            Err(StartError::Failed(why)) => return failed(code::RUNNER_FAILED, why),
        };
        if let Some(interrupt) = watch.check() {
            return interrupted(interrupt);
        }
        timings.container = mark.elapsed();
        timings.started = Some(std::time::Instant::now());
        timings.since_start = began.elapsed();
        tracing::info!(session = %start.session, attempt = start.attempt, ?timings, "an attempt's container is running");
        *held.timings.lock().unwrap_or_else(PoisonError::into_inner) = Some(timings);

        {
            // The job's time starts now that it does.
            let now = self.clock.now();
            let mut state = emitter.entry.state();
            state.running_since = Some(now);
            state.runtime_deadline = Some(now + state.max_runtime);
        }
        emitter.phase(Phase::Running);
        self.watch_job(emitter, watch, start, attempt_store, &scratch, &container, log).await
    }

    /// The job runs: its output becomes the log, its checkpoints go up, and the stop, the lease and the time are enforced,
    /// until it exits; then its end is decided.
    #[allow(clippy::too_many_arguments, clippy::too_many_lines)] // One attempt's whole context, and the loop that watches it: its signals, its stop, its lease and its minute, each in view.
    async fn watch_job(
        &self,
        emitter: &Emitter,
        watch: &mut Watch,
        start: &Start,
        attempt_store: &Arc<dyn ObjectStore>,
        scratch: &Scratch,
        container: &Arc<dyn Container>,
        log: &LogWriter,
    ) -> Ended {
        let begun = std::time::Instant::now();
        let session = start.session.clone();
        // How many lines the job has printed, which the minute's behaviour says (ADR 0038): a count, never a word of them.
        let printed = Arc::new(AtomicU64::new(0));
        let mask = Mask::new(&start.secrets);
        let pump = container.take_output().map(|mut output| {
            let log = log.clone();
            let printed = Arc::clone(&printed);
            tokio::spawn(async move {
                let mut lines = Lines::counting(printed, mask);
                let mut first = true;
                while let Some((stream, bytes)) = output.recv().await {
                    if std::mem::take(&mut first) {
                        tracing::info!(%session, first_output_ms = begun.elapsed().as_millis(), "the job's first output");
                    }
                    lines.push(stream, &bytes, &log);
                }
                lines.finish(&log);
            })
        });
        let checkpoints = Arc::new(tokio::sync::Mutex::new(Checkpoints::default()));
        let (sweeping, sweep_stop) = watch::channel(false);
        let sweeper = tokio::spawn(sweep_loop(
            Arc::clone(&checkpoints),
            Arc::clone(attempt_store),
            scratch.work.clone(),
            start.attempt_prefix.clone(),
            emitter.clone(),
            log.clone(),
            sweep_stop,
            self.tick,
        ));

        let exit = container.wait();
        tokio::pin!(exit);
        let ask_at = ask_to_save_at(Duration::from_secs(u64::from(start.lease_ttl_secs)));
        let mut asked_to_save = false;
        let mut cause: Option<Interrupt> = None;
        let mut kill_at: Option<Duration> = None;
        let mut killed = false;
        // What the runner looks for while the job runs (ADR 0038): listed software among its processes, and lookups of a
        // mining pool; and, every minute, what it did, for an admin who has to decide what the rest cannot.
        let mut lookups = container.take_lookups();
        let mut judge = abuse::Judge::default();
        let mut seen_processes: HashSet<(u32, u64)> = HashSet::new();
        // The version of the list the processes seen so far were judged by: a newer list judges them all again.
        let mut judged_by = String::new();
        let mut look = tokio::time::interval(self.tick * 2);
        let mut minute = tokio::time::interval(self.tick * 60);
        minute.tick().await;
        let mut before = container.traffic().await;
        let mut printed_before = 0;
        let exited = loop {
            tokio::select! {
                exited = &mut exit => break exited,
                _ = look.tick(), if !killed => {
                    // The newest list each time, so an entry that arrives while a session runs is looked for in it too.
                    let blocklist = self.machine.abuse_blocklist();
                    if blocklist.version() != judged_by {
                        judged_by = blocklist.version().to_owned();
                        seen_processes.clear();
                    }
                    for process in container.processes(blocklist.has_hashes()).await {
                        if seen_processes.insert((process.pid, process.started))
                            && let Some(mut finding) = blocklist.check(&process)
                        {
                            // A listed name only tells, but carries the build, so an admin can list it if they confirm.
                            if let abuse::Finding::Name { sha256: build @ None, .. } = &mut finding {
                                *build = container.hash_of(process.pid).await;
                            }
                            if Self::act(&judge.process(&finding), emitter, log) {
                                cause = Some(Interrupt::Abuse);
                                container.signal("KILL").await;
                                killed = true;
                            }
                        }
                    }
                }
                refused = async {
                    match lookups.as_mut() {
                        Some(refused) => refused.recv().await,
                        None => std::future::pending().await,
                    }
                }, if !killed => {
                    if let Some(lookup) = refused
                        && Self::act(&judge.pool_lookup(&lookup.domain), emitter, log)
                    {
                        cause = Some(Interrupt::Abuse);
                        container.signal("KILL").await;
                        killed = true;
                    }
                }
                _ = minute.tick(), if !killed => {
                    let now = container.traffic().await;
                    let lines = printed.load(Ordering::Relaxed);
                    let dropped = now.drops.connections.saturating_sub(before.drops.connections);
                    emitter.send(Event::Behavior {
                        net_out_bytes: now.out_bytes.saturating_sub(before.out_bytes),
                        net_in_bytes: now.in_bytes.saturating_sub(before.in_bytes),
                        printed_lines: lines.saturating_sub(printed_before),
                        conn_drops: dropped,
                    });
                    (before, printed_before) = (now, lines);
                    // Dropped connections only ever tell an admin; they stop no one.
                    Self::act(&judge.minute(dropped, now.drops.connections), emitter, log);
                }
                interrupt = async {
                    match cause {
                        None => watch.next().await,
                        Some(Interrupt::Stop(_)) => watch.next_lapse().await,
                        Some(_) => std::future::pending().await,
                    }
                } => {
                    match interrupt {
                        Interrupt::Stop(Asked { grace_secs: grace, .. }) => {
                            cause = Some(interrupt);
                            log.line("the job was asked to stop: saving its progress");
                            if grace == 0 {
                                container.signal("KILL").await;
                                killed = true;
                            } else {
                                container.signal("TERM").await;
                                kill_at = Some(self.clock.now() + Duration::from_secs(u64::from(grace)));
                            }
                        }
                        Interrupt::LeaseLapsed | Interrupt::TimedOut | Interrupt::Abuse => {
                            cause = Some(interrupt);
                            container.signal("KILL").await;
                            killed = true;
                        }
                    }
                }
                () = tokio::time::sleep(self.tick) => {
                    if !killed && kill_at.is_some_and(|at| self.clock.now() >= at) {
                        log.line("the job didn't stop in time and was killed");
                        container.signal("KILL").await;
                        killed = true;
                    }
                    if !killed && cause.is_none() {
                        // Only asked, never stopped: the renewal may still come, and the job loses nothing if it does.
                        let left = emitter.entry.state().lease_deadline.saturating_sub(self.clock.now());
                        if asked_to_save != (left <= ask_at) {
                            asked_to_save = left <= ask_at;
                            ask_for_a_checkpoint(&scratch.work, asked_to_save, log);
                        }
                    }
                }
            }
        };
        let saves = saves_outputs(cause);
        if saves {
            // Said at once: from here the agent's deadlines leave the job, which is over, for the saving, which has its own.
            emitter.phase(Phase::Uploading);
        }
        let oom = container.oom_killed().await;
        if container.looked_elsewhere() {
            log.line(
                "this job looked up a site that isn't on its list, and was refused. Add the site under Advanced when you book",
            );
        }
        container.remove().await;
        if let Some(pump) = pump {
            let _ = tokio::time::timeout(DRAIN, pump).await;
        }
        let _ = sweeping.send(true);
        if saves && !(cause.is_none() && exited.code == 0) {
            // The session ends here, so its outputs come before a checkpoint still going up, which starts over after them.
            sweeper.abort();
        }
        let _ = sweeper.await;

        self.conclude(emitter, watch, start, attempt_store, scratch, log, &checkpoints, cause, exited.code, oom).await
    }

    /// Tells the control plane what the judge made of a signal (an `Event::Abuse`), and says whether the session is to be
    /// stopped for it. A stop also tells the renter, in their own log, in words that don't say how it was found.
    fn act(verdict: &abuse::Verdict, emitter: &Emitter, log: &LogWriter) -> bool {
        let (report, stopped) = match verdict {
            abuse::Verdict::Nothing => return false,
            abuse::Verdict::Flag(report) => (report, false),
            abuse::Verdict::Stop(report) => (report, true),
        };
        emitter.send(Event::Abuse {
            kind: report.kind,
            detail: report.detail.clone(),
            sha256: report.sha256.clone(),
            count: report.count,
            stopped,
        });
        if stopped {
            tracing::warn!(session = %emitter.entry.session, kind = ?report.kind, detail = %report.detail, "a session was stopped for software that isn't allowed");
            log.line("this session was stopped because it ran software that isn't allowed on IdleO");
        }
        stopped
    }

    /// Uploads the checkpoints a job that's over had finished: it's dead, so they can no longer change under the upload.
    async fn last_checkpoints(
        emitter: &Emitter,
        start: &Start,
        attempt_store: &Arc<dyn ObjectStore>,
        scratch: &Scratch,
        log: &LogWriter,
        checkpoints: &tokio::sync::Mutex<Checkpoints>,
    ) {
        let mut checkpoints = checkpoints.lock().await;
        let emitter = emitter.clone();
        match checkpoints
            .sweep(attempt_store.as_ref(), &scratch.work, &start.attempt_prefix, move |seq| emitter.checkpoint(seq))
            .await
        {
            Ok(lines) => lines.iter().for_each(|line| log.line(line)),
            Err(why) => log.line(format!("a checkpoint couldn't be saved: {why}")),
        }
    }

    /// Decides how a job that has exited and been removed ended, and uploads what it left (the job is dead, so nothing
    /// changes under the upload): all of it from one that finished, and from one that failed, ran out of time or was stopped
    /// for good, what there is time for (ADR 0091). With no stop, lapse or time limit to blame, its exit code and the kernel
    /// say how it ended.
    #[allow(clippy::too_many_arguments)] // The facts of one ended job, gathered by `watch_job`.
    async fn conclude(
        &self,
        emitter: &Emitter,
        watch: &Watch,
        start: &Start,
        attempt_store: &Arc<dyn ObjectStore>,
        scratch: &Scratch,
        log: &LogWriter,
        checkpoints: &tokio::sync::Mutex<Checkpoints>,
        cause: Option<Interrupt>,
        exit_code: i32,
        oom: bool,
    ) -> Ended {
        // Nothing is saved from a lapsed lease or a session stopped for software no renter may run here.
        if let Some(lapsed @ (Interrupt::LeaseLapsed | Interrupt::Abuse)) = cause {
            return interrupted(lapsed);
        }
        let last_checkpoints = Self::last_checkpoints(emitter, start, attempt_store, scratch, log, checkpoints);
        if cause.is_none() && exit_code == 0 {
            last_checkpoints.await;
            return match uploads::upload_outputs(attempt_store.as_ref(), &scratch.work, &start.attempt_prefix).await {
                Ok(uploaded) => {
                    for path in &uploaded.skipped {
                        let path = Mask::new(&start.secrets).hide_text(path);
                        log.line(format!("outputs/{path} isn't a regular file, so it isn't uploaded"));
                    }
                    log.line(format!("outputs uploaded ({} files)", uploaded.manifest.files.len()));
                    Ended::Succeeded
                }
                Err(why) => failed(code::OUTPUTS_UPLOAD_FAILED, why.to_string()),
            };
        }
        if !saves_outputs(cause) {
            // The session goes on elsewhere from its last checkpoint, or was to stop at once.
            last_checkpoints.await;
            return cause.map_or(Ended::Stopped, interrupted);
        }
        let ended = match cause {
            Some(interrupt) => interrupted(interrupt),
            None => self.why_failed(start, scratch, exit_code, oom),
        };
        // Its line names files, and a job can put a secret in a name.
        let mask = Mask::new(&start.secrets);
        let mut unfinished = uploads::Unfinished::default();
        let mut told = false;
        let saving = async {
            let result =
                uploads::save_unfinished(attempt_store.as_ref(), &scratch.work, &start.attempt_prefix, &mut unfinished)
                    .await;
            log.line(mask.hide_text(&unfinished.line(if result.is_err() { " before storage failed" } else { "" })));
            told = true;
            last_checkpoints.await;
        };
        tokio::select! {
            () = saving => {}
            () = watch.saving_ends() => {}
        }
        if !told {
            log.line(mask.hide_text(&unfinished.line(" before time ran out")));
        }
        ended
    }

    /// How a job that ended by itself, and not with 0, failed: the kernel's say, its own about its input, its disk, its code.
    fn why_failed(&self, start: &Start, scratch: &Scratch, exit_code: i32, oom: bool) -> Ended {
        if oom {
            return Ended::Failed {
                code: code::OUT_OF_MEMORY.to_owned(),
                message: "the job used more memory than it was given".to_owned(),
                exit_code: Some(exit_code),
            };
        }
        if let Some(message) = invalid_input_said(&scratch.work) {
            let message = Mask::new(&start.secrets).hide_text(&message);
            return Ended::Failed { code: code::INVALID_INPUT.to_owned(), message, exit_code: Some(exit_code) };
        }
        if self.machine.scratch_free(scratch) < FULL_BELOW {
            return Ended::Failed {
                code: code::SCRATCH_FULL.to_owned(),
                message: "the job filled its scratch disk".to_owned(),
                exit_code: Some(exit_code),
            };
        }
        Ended::Failed {
            code: code::JOB_FAILED.to_owned(),
            message: format!("the job exited with code {exit_code}"),
            exit_code: Some(exit_code),
        }
    }
}

/// Puts up, or takes down, the job's ask for a checkpoint now. The folder is the job's to write, so no link in it is
/// followed; a job that puts something of its own there only loses the ask.
fn ask_for_a_checkpoint(work: &std::path::Path, ask: bool, log: &LogWriter) {
    let Ok(tree) = Tree::open(work) else { return };
    if !ask {
        let _ = tree.remove_file(SAVE_NOW_FILE);
    } else if tree.create_file(SAVE_NOW_FILE).is_ok() {
        log.line("no word from IdleO for a while, so the job is asked to save a checkpoint now");
    }
}

/// Whether what's in a job's outputs folder is saved, by what interrupted it: not when its lease lapsed or it ran software no
/// renter may run here, and after a stop only if the agent asked.
fn saves_outputs(cause: Option<Interrupt>) -> bool {
    match cause {
        None | Some(Interrupt::TimedOut) => true,
        Some(Interrupt::Stop(asked)) => asked.save_outputs,
        Some(Interrupt::LeaseLapsed | Interrupt::Abuse) => false,
    }
}

/// What the job said about its input when it failed: its `idleo-failure.json`, read without following a link, at most 4 KiB,
/// and believed only for the code `invalid_input` (a job can say its renter's input is wrong, and nothing else about itself).
/// The line is the renter's to read, so it's one plain line of at most 200 characters.
fn invalid_input_said(work: &std::path::Path) -> Option<String> {
    use std::io::Read as _;
    let file = Tree::open(work).ok()?.open_file(crate::container::FAILURE_FILE).ok()?;
    let mut text = String::new();
    file.take(4096).read_to_string(&mut text).ok()?;
    let said: serde_json::Value = serde_json::from_str(&text).ok()?;
    if said.get("code")?.as_str()? != code::INVALID_INPUT {
        return None;
    }
    let line: String = said.get("message")?.as_str()?.chars().filter(|c| !c.is_control()).take(200).collect();
    let line = line.trim();
    Some(if line.is_empty() {
        "The job says what you gave it isn't what it needs.".to_owned()
    } else {
        line.to_owned()
    })
}

/// What an attempt has made, to unmake at its end.
#[derive(Default)]
struct Held {
    scratch: Option<Scratch>,
    container: Option<Arc<dyn Container>>,
    /// A renter's own image, deleted when the attempt ends (ADR 0042).
    own_image: Option<String>,
    timings: Arc<Mutex<Option<Timings>>>,
}

/// Where the time went before the job ran, logged for each attempt: the number a renter feels is the sum, then the job's
/// first line.
#[derive(Debug, Default, Clone, Copy)]
#[allow(dead_code)] // Read through `Debug` in the log, which is the point.
struct Timings {
    sandbox: Duration,
    image: Duration,
    scratch: Duration,
    staging: Duration,
    resume: Duration,
    container: Duration,
    since_start: Duration,
    started: Option<std::time::Instant>,
}

#[allow(clippy::too_many_arguments)] // Everything one sweeper task needs, moved in once.
async fn sweep_loop(
    checkpoints: Arc<tokio::sync::Mutex<Checkpoints>>,
    store: Arc<dyn ObjectStore>,
    work: std::path::PathBuf,
    attempt_prefix: String,
    emitter: Emitter,
    log: LogWriter,
    mut stop: watch::Receiver<bool>,
    every: Duration,
) {
    loop {
        tokio::select! {
            () = tokio::time::sleep(every) => {}
            _ = stop.changed() => return,
        }
        if *stop.borrow() {
            return;
        }
        let mut guard = checkpoints.lock().await;
        let reporter = emitter.clone();
        match guard.sweep(store.as_ref(), &work, &attempt_prefix, move |seq| reporter.checkpoint(seq)).await {
            Ok(lines) => lines.iter().for_each(|line| log.line(line)),
            Err(why) => tracing::warn!(%why, "a checkpoint couldn't be saved yet; trying again"),
        }
    }
}

/// Turns a job's output chunks into whole lines, per stream, so stdout and stderr never mix inside a line.
struct Lines {
    stdout: Vec<u8>,
    stderr: Vec<u8>,
    /// How many lines have been written, for the minute's behaviour.
    printed: Arc<AtomicU64>,
    /// The renter's secrets' values, hidden before a line is written (ADR 0088).
    mask: Mask,
}

impl Lines {
    fn counting(printed: Arc<AtomicU64>, mask: Mask) -> Self {
        Self { stdout: Vec::new(), stderr: Vec::new(), printed, mask }
    }

    fn push(&mut self, stream: Stream, bytes: &[u8], log: &LogWriter) {
        let pending = match stream {
            Stream::Stdout => &mut self.stdout,
            Stream::Stderr => &mut self.stderr,
        };
        pending.extend_from_slice(bytes);
        while let Some(end) = pending
            .iter()
            .position(|b| *b == b'\n')
            .map(|newline| newline + 1)
            .or_else(|| (pending.len() >= MAX_LINE).then(|| self.mask.cut(pending, MAX_LINE)))
        {
            let rest = pending.split_off(end);
            let line = std::mem::replace(pending, rest);
            self.printed.fetch_add(1, Ordering::Relaxed);
            log.write(line_with_newline(self.mask.hide(line)));
        }
    }

    fn finish(&mut self, log: &LogWriter) {
        for pending in [&mut self.stdout, &mut self.stderr] {
            if !pending.is_empty() {
                self.printed.fetch_add(1, Ordering::Relaxed);
                log.write(line_with_newline(self.mask.hide(std::mem::take(pending))));
            }
        }
    }
}

fn line_with_newline(mut line: Vec<u8>) -> Vec<u8> {
    if line.last() != Some(&b'\n') {
        line.push(b'\n');
    }
    line
}
