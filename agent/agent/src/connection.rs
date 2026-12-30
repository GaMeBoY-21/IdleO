//! `idleo-agent run`: keeps one mutual-TLS stream open to the control plane, sends heartbeats,
//! reconnects with capped backoff, and renews the certificate before it expires. Sessions run in the
//! [`supervisor`](crate::supervisor), which outlives any one stream: this loop hands it commands and
//! carries its statuses.

use std::collections::HashMap;
use std::fmt;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use agent_proto::v1::agent_gateway_service_client::AgentGatewayServiceClient;
use agent_proto::v1::open_stream_request::Body as AgentBody;
use agent_proto::v1::open_stream_response::Body as ServerBody;
use agent_proto::v1::{
    Ack, GpuTelemetry, Heartbeat, Hello, Offer, OfferDeclineReason, OfferReply, OpenStreamRequest, OpenStreamResponse,
    OutOfDate, RenewCertificateRequest, SelfTestProgress, Welcome,
};
use rustls::RootCertStore;
use time::OffsetDateTime;
use tokio::sync::{mpsc, watch};
use tokio::task::JoinHandle;
use tokio::time::{Instant, MissedTickBehavior};
use tokio_stream::wrappers::ReceiverStream;
use tonic::transport::Channel;
use tonic::{Code, Status, Streaming};
use uuid::Uuid;

use crate::backoff::{Backoff, full_jitter};
use crate::disk::FreeDisk;
use crate::host::{self, Host, Kind};
use crate::lease_clock::LeaseClock;
use crate::local;
use crate::offers::{self, OfferFacts};
use crate::outbox::Outbox;
use crate::pki::{self, NewKey};
use crate::runner::SessionRunner;
use crate::state::{self, StateError};
use crate::supervisor::{self, Shared};
use crate::telemetry::{GpuError, GpuInfo, GpuSource, Readings};
use crate::tls::{self, Target};
use crate::updater::{self, Updater};
use crate::{AGENT_VERSION, new_message_id, system, version};

const RENEW_TIMEOUT: Duration = Duration::from_secs(30);
/// The least time an offer must have left for the agent to accept it.
const REPLY_MARGIN: Duration = Duration::from_millis(10);

/// Every interval and limit the connection manager uses. [`Timing::default`] is production.
#[derive(Debug, Clone)]
pub struct Timing {
    /// The first reconnect ceiling.
    pub backoff_base: Duration,
    /// The highest reconnect ceiling.
    pub backoff_cap: Duration,
    /// How long a connection must stay up after `Welcome` before the backoff resets.
    pub healthy_after: Duration,
    /// The delay after the control plane refuses the certificate or the host, or the
    /// certificate has expired: no faster than this…
    pub slow_retry: Duration,
    /// …plus up to this much jitter.
    pub slow_retry_jitter: Duration,
    /// How long to wait for `Welcome` after sending `Hello`.
    pub welcome_timeout: Duration,
    /// How often to check whether the certificate needs renewing.
    pub renewal_check_every: Duration,
    /// Renew when the certificate has this long or less left.
    pub renew_within: Duration,
    /// How often the GPUs are read.
    pub sample_every: Duration,
    /// How long to wait for the control plane to close the stream on shutdown.
    pub shutdown_grace: Duration,
    /// An `OfferReply` without an `Ack` is resent after this long.
    pub reply_resend_after: Duration,
    /// A `SessionStatus` without an `Ack` is resent after this long.
    pub status_resend_after: Duration,
    /// How often lease deadlines are checked, stream or no stream.
    pub deadline_check_every: Duration,
}

impl Default for Timing {
    fn default() -> Self {
        Self {
            backoff_base: Duration::from_secs(1),
            backoff_cap: Duration::from_secs(60),
            healthy_after: Duration::from_secs(60),
            slow_retry: Duration::from_secs(600),
            slow_retry_jitter: Duration::from_secs(60),
            welcome_timeout: Duration::from_secs(10),
            renewal_check_every: Duration::from_hours(6),
            renew_within: Duration::from_hours(10 * 24),
            sample_every: Duration::from_secs(1),
            shutdown_grace: Duration::from_secs(3),
            reply_resend_after: Duration::from_secs(3),
            status_resend_after: Duration::from_secs(5),
            deadline_check_every: Duration::from_millis(250),
        }
    }
}

/// What `run` needs.
pub struct RunOptions {
    /// Where the control plane is.
    pub target: Target,
    /// The only trust anchors.
    pub roots: Arc<RootCertStore>,
    /// Where the identity lives.
    pub data_dir: PathBuf,
    /// GPU facts and readings.
    pub gpus: Arc<dyn GpuSource>,
    /// Free disk space under the data folder, where sessions' files go.
    pub disk: Arc<dyn FreeDisk>,
    /// The Windows app's hub: auto-pause (whether the owner is at the machine), what the control plane said, the tray's
    /// status and the messages queued for the control plane (ADR 0033).
    pub host: Arc<Host>,
    /// Automatic updates; `None` where the agent isn't installed by the Windows app.
    pub updater: Option<Arc<Updater>>,
    /// The self-test, full or quick; with it the agent serves its local channel, sends a self-test after its first
    /// Welcome when this version and distro haven't reported one, and confirms an update's trial.
    pub self_test: Option<local::SelfTestFn>,
    /// The full self-test the web app can ask for (`RunSelfTest`), each check sent as it ends; `None` for an agent that
    /// can't run one, which refuses.
    pub requested_self_test: Option<local::RequestedSelfTestFn>,
    /// The clock leases and offer expiries count on: one that keeps counting during sleep.
    pub lease_clock: Arc<dyn LeaseClock>,
    /// What runs sessions; `None` for an agent that can't run any yet, which declines offers.
    pub runner: Option<Arc<dyn SessionRunner>>,
    /// Keeping the runner's distribution ready (job images downloaded beforehand) and light (stopped when idle); only with a
    /// container runner (ADR 0035).
    pub care: Option<crate::care::Care>,
    /// Intervals and limits.
    pub timing: Timing,
    /// The minimums this laptop's Windows and driver are held to (ADR 0092); `None` on a machine that isn't a real Windows host.
    pub minimums: Option<Arc<crate::minimums::Guard>>,
    /// Receives an [`Event`] at each step, for tests and diagnostics.
    pub events: Option<mpsc::UnboundedSender<Event>>,
}

/// A step of the connection manager.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Event {
    /// A connection attempt began.
    Connecting,
    /// `Welcome` arrived.
    Welcomed {
        /// The heartbeat interval it set.
        heartbeat_interval: Duration,
    },
    /// The agent will retry after `delay`.
    Retrying {
        /// How long it waits.
        delay: Duration,
        /// The backoff ceiling the delay was drawn under; `None` for the slow retry.
        ceiling: Option<Duration>,
        /// Why the last attempt ended.
        reason: EndReason,
    },
    /// A renewed certificate was saved; the agent reconnects with it.
    Renewed {
        /// When the new certificate expires.
        not_after: OffsetDateTime,
    },
    /// The control plane wouldn't renew yet (`FAILED_PRECONDITION`).
    RenewalDeclined,
    /// The agent answered an offer.
    OfferAnswered {
        /// The offer.
        offer_id: String,
        /// The decline reason, or `None` when accepted.
        declined: Option<OfferDeclineReason>,
    },
}

/// Why a connection attempt ended.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EndReason {
    /// A network or TLS failure, `UNAVAILABLE`, or any other error: normal backoff.
    Failed(String),
    /// `Welcome` didn't arrive in time, or broke the protocol: normal backoff.
    BadWelcome(String),
    /// `ABORTED`: a newer connection for this host replaced ours. Normal backoff.
    Replaced,
    /// `UNAUTHENTICATED` or `PERMISSION_DENIED`: certificate revoked or host suspended. Slow retry.
    Refused(String),
    /// The certificate has expired. Slow retry.
    Expired,
}

impl EndReason {
    fn is_slow(&self) -> bool {
        matches!(self, Self::Refused(_) | Self::Expired)
    }
}

impl fmt::Display for EndReason {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Failed(e) => f.write_str(e),
            Self::BadWelcome(e) => write!(f, "bad Welcome: {e}"),
            Self::Replaced => f.write_str("replaced by a newer connection for this host"),
            Self::Refused(e) => write!(f, "refused by the control plane: {e}"),
            Self::Expired => f.write_str("the host certificate has expired"),
        }
    }
}

/// Why `run` stopped without being asked to.
#[derive(Debug)]
pub enum RunError {
    /// The identity is missing, unreadable or too open.
    State(StateError),
    /// The GPUs can't be read at start.
    Gpu(GpuError),
    /// Sessions can't be set up, for example storage TLS.
    Sessions(String),
}

impl fmt::Display for RunError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::State(e) => e.fmt(f),
            Self::Gpu(e) => e.fmt(f),
            Self::Sessions(e) => f.write_str(e),
        }
    }
}

impl std::error::Error for RunError {}

impl RunError {
    /// The process exit code for this failure (documented in the README).
    #[must_use]
    pub fn exit_code(&self) -> u8 {
        match self {
            Self::State(StateError::NotEnrolled(_)) => 8,
            Self::State(_) => 6,
            Self::Gpu(_) => 7,
            Self::Sessions(_) => 1,
        }
    }
}

enum Outcome {
    Shutdown,
    Renewed,
    Ended { reason: EndReason, healthy_for: Option<Duration> },
}

/// Runs until `shutdown` becomes true. Every attempt reloads the identity, so a re-enrolment
/// while running is picked up at the next reconnect.
///
/// # Errors
/// If the identity is missing or unsafe, or the GPUs can't be read at start.
pub async fn run(mut options: RunOptions, mut shutdown: watch::Receiver<bool>) -> Result<(), RunError> {
    let host_id = state::load(&options.data_dir).map_err(RunError::State)?.host_id;
    let gpus = read_gpus(&options.gpus).await.map_err(RunError::Gpu)?;
    tracing::info!(gpus = gpus.len(), version = AGENT_VERSION, "agent starting");

    let readings = Arc::new(Readings::default());
    let utilisation: supervisor::Utilisation = {
        let readings = Arc::clone(&readings);
        Arc::new(move |gpus: &[String]| readings.take_usage(gpus))
    };
    // What the last run still owed the control plane goes out on the first stream.
    let (kept, waiting) = Outbox::open(&options.data_dir, host_id)
        .map_err(|e| RunError::Sessions(format!("the waiting messages couldn't be opened: {e}")))?;
    options.host.restore(Arc::clone(&kept), waiting.host);
    let (sessions, reports) = supervisor::new(
        Arc::clone(&options.lease_clock),
        utilisation,
        options.runner.clone(),
        gpus.iter().map(|gpu| gpu.uuid.clone()),
        options.data_dir.join("work"),
        kept,
        waiting.sessions,
    )
    .map_err(RunError::Sessions)?;
    // A job keeps running in its runner when the agent restarts (ADR 0035): pick those up before the first connection, so
    // `Hello.running_sessions` tells the control plane the truth and the lease is renewed again.
    if let Some(runner) = &options.runner {
        let adopted = runner.adopt().await;
        if !adopted.is_empty() {
            sessions.lock().adopt(adopted);
        }
    }
    let supervising = AbortOnDrop(tokio::spawn(supervisor::supervise(
        sessions.clone(),
        reports,
        options.timing.deadline_check_every,
    )));

    let sampler = AbortOnDrop(tokio::spawn(sample(
        Arc::clone(&options.gpus),
        Arc::clone(&readings),
        Arc::clone(&options.host),
        options.timing.sample_every,
    )));
    let watching = AbortOnDrop(tokio::spawn(host::watch(
        Arc::clone(&options.host),
        sessions.clone(),
        options.timing.sample_every,
    )));
    #[cfg(windows)]
    host::stop_jobs_when_windows_ends(sessions.clone());
    let serving = options.self_test.clone().map(|self_test| {
        AbortOnDrop(tokio::spawn(local::serve_pipe(local::Context {
            host: Arc::clone(&options.host),
            sessions: sessions.clone(),
            self_test,
            poll: Duration::from_secs(1),
        })))
    });
    let caring = options.care.take().map(|mut care| {
        care.largest_gpu_vram_mb = gpus.iter().map(|gpu| gpu.vram_mb).max().unwrap_or(0);
        AbortOnDrop(tokio::spawn(care.run(Arc::clone(&options.host), sessions.clone())))
    });
    let updating = options.updater.clone().map(|updater| {
        AbortOnDrop(tokio::spawn(install_when_idle(updater, Arc::clone(&options.host), sessions.clone())))
    });
    // The abuse blocklist the agent last verified (ADR 0038) goes to the runner as it starts, if the runner is up and has an
    // older one; a runner that is asleep takes it when a session wakes it.
    let blocklist = crate::blocklist::Keeper::open(&options.data_dir);
    if let (Some((file, signature)), Some(runner)) = (blocklist.signed(), &options.runner) {
        runner.blocklist(file, signature);
    }
    let mut manager = Manager {
        blocklist,
        backoff: Backoff::new(options.timing.backoff_base, options.timing.backoff_cap),
        next_renewal_check: Instant::now(),
        readings,
        sessions,
        options,
        welcomed_once: false,
        requested_runs: RequestedRuns::default(),
    };
    let result = manager.run(&mut shutdown).await;
    drop((sampler, watching, serving, updating, caring));
    drop(supervising);
    result
}

struct Manager {
    /// The newest verified abuse blocklist.
    blocklist: crate::blocklist::Keeper,
    options: RunOptions,
    backoff: Backoff,
    next_renewal_check: Instant,
    readings: Arc<Readings>,
    sessions: Shared,
    /// Whether this process has been welcomed before: its first Welcome may send a self-test.
    welcomed_once: bool,
    /// The self-tests the web app asked for.
    requested_runs: RequestedRuns,
}

/// The self-tests asked for in the web app: one at a time, and each run id answered once however often it is resent.
#[derive(Default)]
struct RequestedRuns {
    /// Run ids already answered or started.
    seen: std::collections::HashSet<String>,
    /// Whether one is running now.
    running: Arc<std::sync::atomic::AtomicBool>,
}

impl Manager {
    fn emit(&self, event: Event) {
        if let Some(events) = &self.options.events {
            let _ = events.send(event);
        }
    }

    async fn run(&mut self, shutdown: &mut watch::Receiver<bool>) -> Result<(), RunError> {
        loop {
            if *shutdown.borrow_and_update() {
                return Ok(());
            }
            let outcome = self.attempt(shutdown).await?;
            self.options.host.set_reachable(false);
            if matches!(&outcome, Outcome::Ended { reason: EndReason::Refused(_), .. }) {
                self.options.host.refused();
            }
            if let Outcome::Ended { reason: EndReason::Failed(why), .. } = &outcome {
                self.options.host.connection_failed(why);
            }
            let (reason, healthy_for) = match outcome {
                Outcome::Shutdown => return Ok(()),
                Outcome::Renewed => continue,
                Outcome::Ended { reason, healthy_for } => (reason, healthy_for),
            };
            if healthy_for.is_some_and(|up| up >= self.options.timing.healthy_after) {
                self.backoff.reset();
            }
            let (delay, ceiling) = if reason.is_slow() {
                (self.options.timing.slow_retry + full_jitter(self.options.timing.slow_retry_jitter), None)
            } else {
                let ceiling = self.backoff.next_ceiling();
                (full_jitter(ceiling), Some(ceiling))
            };
            log_end(&reason, delay);
            self.emit(Event::Retrying { delay, ceiling, reason });
            tokio::select! {
                () = tokio::time::sleep(delay) => {}
                () = stopped(shutdown) => return Ok(()),
            }
        }
    }

    async fn attempt(&mut self, shutdown: &mut watch::Receiver<bool>) -> Result<Outcome, RunError> {
        self.emit(Event::Connecting);
        let identity = state::load(&self.options.data_dir).map_err(RunError::State)?;
        if identity.not_after <= OffsetDateTime::now_utc() {
            tracing::error!(
                host_id = %identity.host_id,
                expired = %state::format_time(identity.not_after),
                "the host certificate has expired, so the control plane will refuse it; get a new enrolment code from \
                 the web app and run `idleo-agent enrol --code <code> --force`"
            );
            return Ok(Outcome::Ended { reason: EndReason::Expired, healthy_for: None });
        }
        let host_id = identity.host_id;
        let not_after = identity.not_after;
        let config = match tls::client_config(&self.options.roots, Some((identity.chain, identity.key))) {
            Ok(config) => config,
            Err(e) => return Ok(failed(format!("the host key doesn't suit its certificate: {e}"))),
        };
        let channel = match self.options.target.connect(config).await {
            Ok(channel) => channel,
            Err(e) => return Ok(failed(tls::describe(&e))),
        };
        Ok(self.session(channel, host_id, not_after, shutdown).await)
    }

    #[allow(clippy::too_many_lines)] // One select loop: splitting it would scatter the stream's state.
    async fn session(
        &mut self,
        channel: Channel,
        host_id: Uuid,
        not_after: OffsetDateTime,
        shutdown: &mut watch::Receiver<bool>,
    ) -> Outcome {
        let gpus = match read_gpus(&self.options.gpus).await {
            Ok(gpus) => gpus,
            Err(e) => return failed(format!("couldn't read the GPUs: {e}")),
        };
        let largest_gpu_vram_mb = gpus.iter().map(|gpu| gpu.vram_mb).max().unwrap_or(0);
        let (outbound, requests) = mpsc::channel(16);
        let takes_job_secrets = self.options.runner.as_ref().is_some_and(|runner| runner.takes_secrets());
        let takes_input_pieces = self.options.runner.as_ref().is_some_and(|runner| runner.takes_pieces());
        let limits = self.options.host.settings().limits;
        let linux_mb = self.options.runner.as_ref().and_then(|runner| runner.linux_memory_mb());
        let machine = system::machine(&self.options.data_dir, &limits, linux_mb, takes_job_secrets, takes_input_pieces);
        // What the control plane was last told of what may change while we're connected.
        let mut told = (limits.max_memory_percent, limits.max_disk_gb, linux_mb);
        let hello = Hello {
            host_minimums_version: self.options.minimums.as_ref().map(|held| held.version()).unwrap_or_default(),
            ..hello(
                gpus,
                self.sessions.lock().running(),
                self.options.disk.free_mb(),
                self.blocklist.version(),
                machine,
            )
        };
        tracing::debug!(?hello, "sending Hello");
        // Hello goes in before the call starts: the control plane answers nothing until it has it.
        if outbound.send(envelope(AgentBody::Hello(hello))).await.is_err() {
            return failed("the stream closed before Hello".to_owned());
        }

        let deadline = Instant::now() + self.options.timing.welcome_timeout;
        let mut client = AgentGatewayServiceClient::new(channel.clone());
        let welcome = tokio::time::timeout_at(deadline, async {
            let mut inbound = client.open_stream(ReceiverStream::new(requests)).await?.into_inner();
            let first = inbound.message().await?;
            Ok::<_, Status>((inbound, first))
        });
        let (mut inbound, policy) = match welcome.await {
            Err(_) => return bad_welcome(format!("no Welcome within {:?}", self.options.timing.welcome_timeout)),
            Ok(Err(status)) => return ended_by(&status, None),
            Ok(Ok((_, None))) => return failed("the stream closed before Welcome".to_owned()),
            Ok(Ok((inbound, Some(message)))) => match check_welcome(message) {
                Ok(policy) => (inbound, policy),
                Err(e) => return bad_welcome(e),
            },
        };
        let interval = policy.heartbeat_interval;
        let welcomed_at = Instant::now();
        self.options.host.set_server_time(policy.server_time);
        tracing::info!(%host_id, heartbeat_interval = ?interval, "connected");
        self.emit(Event::Welcomed { heartbeat_interval: interval });
        self.options.host.set_reachable(true);
        self.options.host.set_prefetch_images(policy.prefetch_images.clone());
        self.after_welcome();

        let mut heartbeats = tokio::time::interval_at(welcomed_at + interval, interval);
        heartbeats.set_missed_tick_behavior(MissedTickBehavior::Delay);
        let mut renewal: Option<JoinHandle<Renewal>> = None;
        let healthy_for = || Some(welcomed_at.elapsed());
        // Offer replies kept until acked, by message id, with when they were last sent (ADR 0015).
        let mut unacked: HashMap<String, (OpenStreamRequest, Instant)> = HashMap::new();
        let mut resends = tokio::time::interval(Duration::from_secs(1));
        resends.set_missed_tick_behavior(MissedTickBehavior::Delay);
        // Every status not yet acked goes out again on this new stream (ADR 0016).
        self.sessions.lock().unsend_all();
        let due = self.sessions.lock().due(Instant::now(), self.options.timing.status_resend_after);
        for status in due {
            let _ = outbound.send(status).await;
        }
        self.options.host.unsend_all();
        for message in self.options.host.due(Instant::now(), self.options.timing.status_resend_after) {
            let _ = outbound.send(message).await;
        }

        let mut woke = self.options.host.resumes();
        woke.borrow_and_update();
        loop {
            tokio::select! {
                () = stopped(shutdown) => {
                    close(outbound, inbound, self.options.timing.shutdown_grace).await;
                    tracing::info!("stream closed for shutdown");
                    return Outcome::Shutdown;
                }
                // The laptop slept: the stream is dead whatever it thinks. Drop it and connect again at once; if the network
                // isn't back yet that fails and the usual backoff takes over, so it never hammers the server.
                Ok(()) = woke.changed() => return Outcome::Renewed,
                _ = heartbeats.tick() => {
                    // The owner changed what jobs get or the disk limit, or the runner has now said what Linux has.
                    let limits = self.options.host.settings().limits;
                    let linux_mb = self.options.runner.as_ref().and_then(|runner| runner.linux_memory_mb());
                    let now_told = (limits.max_memory_percent, limits.max_disk_gb, linux_mb);
                    let machine = (now_told != told).then(|| {
                        told = now_told;
                        system::machine(&self.options.data_dir, &limits, linux_mb, takes_job_secrets, takes_input_pieces)
                    });
                    let heartbeat = Heartbeat {
                        gpus: self.readings.summarise().into_iter().map(|r| GpuTelemetry {
                            uuid: r.uuid,
                            temp_c: r.temp_c,
                            util_pct: r.util_pct,
                            vram_used_mb: r.vram_used_mb,
                            power_w: r.power_w,
                        }).collect(),
                        // Measured by the onboarding benchmark, which doesn't exist yet.
                        net_up_kbps: 0,
                        owner_active: self.owner_active(),
                        sessions: self.sessions.lock().running(),
                        free_disk_mb: self.options.disk.free_mb(),
                        cached_images: self.options.host.cached_images(),
                        out_of_date: self.options.host.out_of_date().into(),
                        mirrored_network: self.options.host.mirrored_network(),
                        machine,
                        windows_restart_pending: self.options.host.restart_pending(),
                        too_hot: self.options.host.too_hot(),
                        failed_checks: self.options.host.failed_checks(),
                    };
                    // A send fails only once the stream has ended; the next read says why.
                    let _ = outbound.send(envelope(AgentBody::Heartbeat(heartbeat))).await;
                }
                () = self.sessions.changed() => {
                    let due = self.sessions.lock().due(Instant::now(), self.options.timing.status_resend_after);
                    for status in due {
                        let _ = outbound.send(status).await;
                    }
                }
                () = self.options.host.changed() => {
                    for message in self.options.host.due(Instant::now(), self.options.timing.status_resend_after) {
                        let _ = outbound.send(message).await;
                    }
                }
                _ = resends.tick() => {
                    let now = Instant::now();
                    let due = self.sessions.lock().due(now, self.options.timing.status_resend_after);
                    for status in due {
                        let _ = outbound.send(status).await;
                    }
                    for message in self.options.host.due(now, self.options.timing.status_resend_after) {
                        let _ = outbound.send(message).await;
                    }
                    for (request, sent_at) in unacked.values_mut() {
                        if now.duration_since(*sent_at) >= self.options.timing.reply_resend_after {
                            tracing::debug!(message_id = %request.message_id, "resending an unacked offer reply");
                            *sent_at = now;
                            let _ = outbound.send(request.clone()).await;
                        }
                    }
                }
                message = inbound.message() => match message {
                    Ok(Some(OpenStreamResponse { body: Some(ServerBody::Offer(offer)), .. })) => {
                        let received_at = self.options.lease_clock.now();
                        let (running_sessions, can_run) = {
                            let mut sessions = self.sessions.lock();
                            (i32::try_from(sessions.running().len()).unwrap_or(i32::MAX), sessions.can_run())
                        };
                        let updating = self.options.host.update_phase() == idleo_release::channel::UpdatePhase::Installing;
                        let owner_active = self.owner_active();
                        let limits = self.options.host.settings().limits;
                        // The host's own heat limit counts when it is lower than the control plane's.
                        let temp_cap_c = policy.gpu_temp_cap_c.min(i32::try_from(limits.max_gpu_temp_c).unwrap_or(i32::MAX));
                        let memory_cap_mb = crate::system::total_memory_mb()
                            .map(|total| {
                                let linux_mb = self.options.runner.as_ref().and_then(|runner| runner.linux_memory_mb());
                                i32::try_from(limits.memory_to_offer_mb(total, linux_mb)).unwrap_or(i32::MAX)
                            });
                        let holds = self.options.host.holds();
                        let now = time::OffsetDateTime::now_utc();
                        let owner_stopped = holds.emergency_stopped || holds.in_maintenance(now);
                        let free_in = self.options.host.free_in(now);
                        let facts = |vram_needed_mb, memory_needed_mb, expired, max_runtime| OfferFacts {
                            expired,
                            shutting_down: *shutdown.borrow() || updating,
                            can_run,
                            self_test_running: self.requested_runs.running.load(std::sync::atomic::Ordering::SeqCst)
                                || self.options.host.checking()
                                || self.options.host.cleaning(),
                            running_sessions,
                            max_concurrent_sessions: policy.max_concurrent_sessions,
                            owner_active,
                            out_of_date: self.options.host.out_of_date() != OutOfDate::Unspecified,
                            mirrored_network: self.options.host.mirrored_network(),
                            check_failed: !self.options.host.failed_checks().is_empty(),
                            hottest_gpu_c: self.readings.hottest_latest_c(),
                            gpu_temp_cap_c: temp_cap_c,
                            largest_gpu_vram_mb,
                            vram_needed_mb,
                            memory_cap_mb,
                            memory_needed_mb,
                            owner_stopped,
                            free_in,
                            max_runtime,
                        };
                        if let Some(reply) = self.answer(offer, received_at, facts) {
                            if let Some(AgentBody::OfferReply(answer)) = &reply.body {
                                self.options.host.offer_answered(answer.accepted);
                                if answer.accepted && let Some(runner) = &self.options.runner {
                                    // A stopped distribution takes seconds to come up: start it as the offer is taken.
                                    runner.warm();
                                }
                            }
                            unacked.insert(reply.message_id.clone(), (reply.clone(), Instant::now()));
                            let _ = outbound.send(reply).await;
                        }
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::StartSession(start)) })) => {
                        let received_at = self.options.lease_clock.now();
                        let ack = self.sessions.lock().start(&message_id, start, received_at);
                        if let Some(ack) = ack {
                            let _ = outbound.send(ack).await;
                        }
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::InputPieces(landed)) })) => {
                        let ack = self.sessions.lock().input_pieces(&message_id, &landed);
                        if let Some(ack) = ack {
                            let _ = outbound.send(ack).await;
                        }
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::RefreshCredentials(refresh)) })) => {
                        let received_at = self.options.lease_clock.now();
                        let ack = self.sessions.lock().refresh(&message_id, &refresh, received_at);
                        if let Some(ack) = ack {
                            let _ = outbound.send(ack).await;
                        }
                    }
                    Ok(Some(OpenStreamResponse { body: Some(ServerBody::LeaseRenew(renew)), .. })) => {
                        let received_at = self.options.lease_clock.now();
                        self.sessions.lock().renew(&renew, received_at);
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::StopSession(stop)) })) => {
                        let ack = self.sessions.lock().stop(&message_id, &stop);
                        if let Some(ack) = ack {
                            let _ = outbound.send(ack).await;
                        }
                    }
                    Ok(Some(OpenStreamResponse { body: Some(ServerBody::Ack(ack)), .. })) => {
                        if unacked.remove(&ack.acked_message_id).is_some() {
                            // An offer reply.
                        } else if let Some(kind) = self.options.host.acked(&ack.acked_message_id) {
                            if kind == Kind::UpdateResult && let Some(updater) = &self.options.updater {
                                updater.result_acked();
                            }
                        } else {
                            self.sessions.lock().acked(&ack.acked_message_id);
                        }
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::HostStatus(status)) })) => {
                        let _ = outbound.send(ack_for(&message_id)).await;
                        tracing::debug!(state = ?status.state(), "the control plane said where this host stands");
                        self.options.host.on_host_status(&status);
                        self.sessions.lock().set_emergency_stopped(self.options.host.holds().emergency_stopped);
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::UpdateAgent(update)) })) => {
                        let _ = outbound.send(ack_for(&message_id)).await;
                        if let Some(updater) = &self.options.updater {
                            tracing::info!(version = %update.version, "an update was offered");
                            updater.offer(update);
                        } else {
                            tracing::debug!("an update was offered, but this agent wasn't installed by the app");
                        }
                    }
                    Ok(Some(OpenStreamResponse { body: Some(ServerBody::SpeedTestGrant(grant)), .. })) => {
                        self.options.host.speed_grant(grant);
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::UpdateBlocklist(update)) })) => {
                        let _ = outbound.send(ack_for(&message_id)).await;
                        match self.blocklist.offer(&update) {
                            Ok(Some((file, signature))) => {
                                tracing::info!(version = %update.version, "a newer abuse blocklist was verified and kept");
                                if let Some(runner) = &self.options.runner {
                                    runner.blocklist(file, signature);
                                }
                            }
                            Ok(None) => tracing::debug!(version = %update.version, "the abuse blocklist is already held"),
                            Err(why) => tracing::warn!(version = %update.version, %why, "an abuse blocklist was refused"),
                        }
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::UpdateHostMinimums(update)) })) => {
                        let _ = outbound.send(ack_for(&message_id)).await;
                        if let Some(minimums) = &self.options.minimums {
                            match minimums.offer(&update) {
                                Ok(true) => {
                                    tracing::info!(version = %update.version, "newer minimums for Windows and the driver were verified and kept");
                                    minimums.look_now();
                                }
                                Ok(false) => tracing::debug!(version = %update.version, "the minimums in force are as new"),
                                Err(why) => tracing::warn!(version = %update.version, %why, "a list of minimums was refused"),
                            }
                        }
                    }
                    Ok(Some(OpenStreamResponse { message_id, body: Some(ServerBody::RunSelfTest(run)) })) => {
                        let _ = outbound.send(ack_for(&message_id)).await;
                        self.run_requested_self_test(&run.run_id);
                    }
                    Ok(Some(message)) => log_unhandled(&message),
                    Ok(None) => return Outcome::Ended {
                        reason: EndReason::Failed("the control plane closed the stream".to_owned()),
                        healthy_for: healthy_for(),
                    },
                    Err(status) => return ended_by(&status, healthy_for()),
                },
                () = tokio::time::sleep_until(self.next_renewal_check), if renewal.is_none() => {
                    self.next_renewal_check = Instant::now() + self.options.timing.renewal_check_every;
                    let left = not_after - OffsetDateTime::now_utc();
                    if left <= self.options.timing.renew_within {
                        tracing::info!(not_after = %state::format_time(not_after), "renewing the host certificate");
                        renewal = Some(tokio::spawn(renew(
                            channel.clone(),
                            Arc::clone(&self.options.roots),
                            self.options.data_dir.clone(),
                            host_id,
                        )));
                    } else {
                        tracing::debug!(not_after = %state::format_time(not_after), "certificate renewal not due");
                    }
                }
                result = async { renewal.as_mut().expect("guarded").await }, if renewal.is_some() => {
                    renewal = None;
                    match result.unwrap_or_else(|e| Renewal::Failed(format!("renewal task failed: {e}"))) {
                        Renewal::Saved(not_after) => {
                            tracing::info!(not_after = %state::format_time(not_after), "certificate renewed; reconnecting with it");
                            self.emit(Event::Renewed { not_after });
                            close(outbound, inbound, self.options.timing.shutdown_grace).await;
                            return Outcome::Renewed;
                        }
                        Renewal::Declined(message) => {
                            tracing::info!(%message, "the control plane won't renew yet; checking again later");
                            self.emit(Event::RenewalDeclined);
                        }
                        Renewal::Failed(e) => tracing::warn!(error = %e, "certificate renewal failed; checking again later"),
                    }
                }
            }
        }
    }
}

impl Manager {
    /// Whether the owner is at the machine now: a fresh step of auto-pause.
    fn owner_active(&self) -> bool {
        let running = !self.sessions.lock().running().is_empty();
        self.options.host.step(running).0
    }

    /// After every Welcome: an update's trial is confirmed (or a rollback reported), and after the first Welcome a
    /// self-test is sent if this version and distro haven't reported one (after enrolment, and after an update).
    fn after_welcome(&mut self) {
        let Some(self_test) = self.options.self_test.clone() else { return };
        if let Some(updater) = self.options.updater.clone() {
            let quick = Arc::clone(&self_test);
            tokio::spawn(async move {
                updater.welcomed(async move { quick(true).await.passed }).await;
            });
        }
        if std::mem::replace(&mut self.welcomed_once, true) {
            return;
        }
        let marker = self.options.data_dir.join(SELF_TEST_MARKER);
        let distro =
            self.options.updater.as_ref().map_or_else(String::new, |updater| updater.distro().unwrap_or_default());
        let stamp = format!("{AGENT_VERSION} {distro}");
        if std::fs::read_to_string(&marker).is_ok_and(|text| text.trim() == stamp) {
            return;
        }
        let host = Arc::clone(&self.options.host);
        tokio::spawn(async move {
            let report = self_test(false).await;
            tracing::info!(passed = report.passed, "self-test done; reporting it");
            host.queue(AgentBody::SelfTestReport(report.to_message()), Kind::SelfTest);
            let _ = std::fs::write(&marker, format!("{stamp}\n"));
        });
    }

    /// The web app asked for the full self-test: each check is sent as it ends, then the report, all carrying `run_id`.
    /// Refused, with the reason, while a session runs or another requested run is going; a resent command for a run
    /// already started is ignored.
    fn run_requested_self_test(&mut self, run_id: &str) {
        if Uuid::parse_str(run_id).is_err() || !self.requested_runs.seen.insert(run_id.to_owned()) {
            return;
        }
        let host = Arc::clone(&self.options.host);
        let refuse = |why: &str| {
            host.queue(
                AgentBody::SelfTestProgress(SelfTestProgress {
                    run_id: run_id.to_owned(),
                    check: None,
                    refused: why.to_owned(),
                }),
                Kind::SelfTest,
            );
        };
        let Some(run) = self.options.requested_self_test.clone() else {
            refuse("session_running");
            return;
        };
        if !self.sessions.lock().running().is_empty() {
            refuse("session_running");
            return;
        }
        if self.requested_runs.running.swap(true, std::sync::atomic::Ordering::SeqCst) {
            refuse("already_running");
            return;
        }
        let running = Arc::clone(&self.requested_runs.running);
        let run_id = run_id.to_owned();
        tokio::spawn(async move {
            let progress_host = Arc::clone(&host);
            let progress_id = run_id.clone();
            let sink: Arc<crate::self_test::CheckSink<'static>> = Arc::new(move |check| {
                progress_host.queue(
                    AgentBody::SelfTestProgress(SelfTestProgress {
                        run_id: progress_id.clone(),
                        check: Some(check.to_message()),
                        refused: String::new(),
                    }),
                    Kind::SelfTest,
                );
            });
            let report = run(sink).await;
            tracing::info!(passed = report.passed, %run_id, "the requested self-test is done; reporting it");
            host.queue(AgentBody::SelfTestReport(report.to_message_for(&run_id)), Kind::SelfTest);
            running.store(false, std::sync::atomic::Ordering::SeqCst);
        });
    }

    /// Decides on an offer within its `expires_in`, counted from receipt; the reply to send, or `None`
    /// for an invalid offer, which is ignored (it expires at the control plane).
    fn answer(
        &self,
        offer: Offer,
        received_at: Duration,
        facts: impl Fn(i32, i32, bool, Option<Duration>) -> OfferFacts,
    ) -> Option<OpenStreamRequest> {
        let expires_in =
            offer.expires_in.and_then(|value| Duration::try_from(value).ok()).filter(|value| !value.is_zero());
        let (Some(spec), Some(expires_in)) = (offer.spec.as_ref(), expires_in) else {
            tracing::warn!(offer_id = %offer.offer_id, "ignored an offer without a spec or an expiry");
            return None;
        };
        if offer.offer_id.is_empty() {
            tracing::warn!("ignored an offer without an id");
            return None;
        }
        // A reply needs time to arrive: one sent with less than this left counts as too late.
        let expired = self.options.lease_clock.now() + REPLY_MARGIN >= received_at + expires_in;
        let max_runtime = spec.max_runtime.and_then(|longest| Duration::try_from(longest).ok());
        let decision = offers::decide(&facts(spec.vram_needed_mb, spec.memory_mb, expired, max_runtime));
        let declined = decision.err();
        match declined {
            None => tracing::info!(offer_id = %offer.offer_id, image = %spec.image, "accepted an offer"),
            Some(reason) => tracing::info!(offer_id = %offer.offer_id, ?reason, "declined an offer"),
        }
        self.emit(Event::OfferAnswered { offer_id: offer.offer_id.clone(), declined });
        Some(envelope(AgentBody::OfferReply(OfferReply {
            offer_id: offer.offer_id,
            accepted: declined.is_none(),
            decline_reason: declined.unwrap_or(OfferDeclineReason::Unspecified).into(),
        })))
    }
}

/// Resolves once shutdown is requested (or whoever could request it has gone).
async fn stopped(shutdown: &mut watch::Receiver<bool>) {
    let _ = shutdown.wait_for(|stop| *stop).await;
}

fn failed(reason: String) -> Outcome {
    Outcome::Ended { reason: EndReason::Failed(reason), healthy_for: None }
}

fn bad_welcome(reason: String) -> Outcome {
    Outcome::Ended { reason: EndReason::BadWelcome(reason), healthy_for: None }
}

fn ended_by(status: &Status, healthy_for: Option<Duration>) -> Outcome {
    let reason = match status.code() {
        Code::Aborted => EndReason::Replaced,
        Code::Unauthenticated | Code::PermissionDenied => {
            EndReason::Refused(format!("{:?}: {}", status.code(), status.message()))
        }
        _ => EndReason::Failed(tls::describe(status)),
    };
    Outcome::Ended { reason, healthy_for }
}

fn log_end(reason: &EndReason, delay: Duration) {
    match reason {
        EndReason::Replaced => tracing::warn!(
            retry_in = ?delay,
            "the control plane replaced this connection with a newer one for the same host; if this repeats, another \
             machine may be using this host's certificate"
        ),
        EndReason::Refused(e) => tracing::error!(
            error = %e,
            retry_in = ?delay,
            "the control plane refused this host: its certificate was revoked or the host is suspended; re-enrol \
             with a new code from the web app, or contact support. Retrying slowly in case the host is reinstated"
        ),
        EndReason::Expired => tracing::warn!(retry_in = ?delay, "waiting for a new enrolment"),
        EndReason::Failed(_) | EndReason::BadWelcome(_) => {
            tracing::warn!(reason = %reason, retry_in = ?delay, "disconnected; reconnecting");
        }
    }
}

fn envelope(body: AgentBody) -> OpenStreamRequest {
    OpenStreamRequest { message_id: new_message_id(), body: Some(body) }
}

fn hello(
    gpus: Vec<GpuInfo>,
    running_sessions: Vec<agent_proto::v1::RunningSession>,
    free_disk_mb: Option<i32>,
    blocklist_version: String,
    machine: agent_proto::v1::MachineInfo,
) -> Hello {
    Hello {
        agent_version: AGENT_VERSION.to_owned(),
        os: system::os().into(),
        os_version: system::os_version(),
        gpus: gpus
            .into_iter()
            .map(|gpu| agent_proto::v1::GpuInfo {
                uuid: gpu.uuid,
                name: gpu.name,
                vram_mb: gpu.vram_mb,
                driver_version: gpu.driver_version,
                cuda_driver_version: gpu.cuda_driver_version,
                compute_capability: gpu.compute_capability,
            })
            .collect(),
        running_sessions,
        free_disk_mb,
        blocklist_version,
        machine: Some(machine),
        host_minimums_version: String::new(),
    }
}

/// The rules `Welcome` sets for this connection.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Policy {
    heartbeat_interval: Duration,
    gpu_temp_cap_c: i32,
    max_concurrent_sessions: i32,
    /// The job images worth downloading beforehand, with the GPU memory each needs (ADR 0035).
    prefetch_images: Vec<(String, i32)>,
    /// The control plane's time as it welcomed us, in unix seconds: what this laptop's clock is checked against.
    server_time: Option<i64>,
}

/// Checks `Welcome` against ADR 0007 and returns its policy.
fn check_welcome(message: OpenStreamResponse) -> Result<Policy, String> {
    if message.message_id.is_empty() {
        return Err("the message has no message_id".to_owned());
    }
    let Some(ServerBody::Welcome(Welcome {
        policy: Some(policy),
        minimum_agent_version,
        prefetch_images,
        server_time,
    })) = message.body
    else {
        return Err("the first message isn't a Welcome with a policy".to_owned());
    };
    let interval = policy
        .heartbeat_interval
        .and_then(|interval| Duration::try_from(interval).ok())
        .filter(|interval| !interval.is_zero())
        .ok_or("the heartbeat interval is missing or zero")?;
    if policy.gpu_temp_cap_c <= 0 || policy.max_concurrent_sessions <= 0 {
        return Err("the temperature cap or session limit is zero".to_owned());
    }
    if minimum_agent_version.is_empty() {
        return Err("minimum_agent_version is empty".to_owned());
    }
    match version::is_newer(&minimum_agent_version, AGENT_VERSION) {
        Some(true) => tracing::error!(
            minimum = %minimum_agent_version,
            ours = AGENT_VERSION,
            "THIS AGENT IS OLDER THAN THE CONTROL PLANE SUPPORTS: it will get no work until it is updated; install the \
             latest agent"
        ),
        Some(false) => {}
        None => tracing::warn!(minimum = %minimum_agent_version, "minimum_agent_version isn't a semantic version"),
    }
    Ok(Policy {
        heartbeat_interval: interval,
        gpu_temp_cap_c: policy.gpu_temp_cap_c,
        max_concurrent_sessions: policy.max_concurrent_sessions,
        prefetch_images: prefetch_images
            .into_iter()
            .filter(|image| !image.image.is_empty() && image.image.contains("@sha256:"))
            .map(|image| (image.image, image.min_vram_mb))
            .collect(),
        server_time: server_time.map(|time| time.seconds),
    })
}

fn log_unhandled(message: &OpenStreamResponse) {
    let kind = match &message.body {
        Some(ServerBody::Welcome(_)) => "Welcome",
        Some(ServerBody::Offer(_)) => "Offer",
        Some(ServerBody::StartSession(_)) => "StartSession",
        Some(ServerBody::InputPieces(_)) => "InputPieces",
        Some(ServerBody::LeaseRenew(_)) => "LeaseRenew",
        Some(ServerBody::StopSession(_)) => "StopSession",
        Some(ServerBody::UpdateAgent(_)) => "UpdateAgent",
        Some(ServerBody::Ack(_)) => "Ack",
        Some(ServerBody::RefreshCredentials(_)) => "RefreshCredentials",
        Some(ServerBody::HostStatus(_)) => "HostStatus",
        Some(ServerBody::SpeedTestGrant(_)) => "SpeedTestGrant",
        Some(ServerBody::RunSelfTest(_)) => "RunSelfTest",
        Some(ServerBody::UpdateBlocklist(_)) => "UpdateBlocklist",
        Some(ServerBody::UpdateHostMinimums(_)) => "UpdateHostMinimums",
        None => "empty",
    };
    tracing::debug!(kind, message_id = %message.message_id, "message not handled by this agent version; ignored");
}

/// Half-closes our side, then waits briefly for the control plane to finish the stream.
async fn close(outbound: mpsc::Sender<OpenStreamRequest>, mut inbound: Streaming<OpenStreamResponse>, grace: Duration) {
    drop(outbound);
    let _ = tokio::time::timeout(grace, async { while let Ok(Some(_)) = inbound.message().await {} }).await;
}

enum Renewal {
    Saved(OffsetDateTime),
    Declined(String),
    Failed(String),
}

/// Renews over the current connection with a new key pair; saves only a certificate that passes
/// every check.
async fn renew(channel: Channel, roots: Arc<RootCertStore>, data_dir: PathBuf, host_id: Uuid) -> Renewal {
    let key = match NewKey::generate() {
        Ok(key) => key,
        Err(e) => return Renewal::Failed(format!("couldn't generate a key: {e}")),
    };
    let csr_der = match key.csr_der() {
        Ok(csr) => csr,
        Err(e) => return Renewal::Failed(format!("couldn't build the CSR: {e}")),
    };
    let mut client = AgentGatewayServiceClient::new(channel);
    let call = client.renew_certificate(RenewCertificateRequest { csr_der });
    let response = match tokio::time::timeout(RENEW_TIMEOUT, call).await {
        Err(_) => return Renewal::Failed("no answer within 30 seconds".to_owned()),
        Ok(Err(status)) if status.code() == Code::FailedPrecondition => {
            return Renewal::Declined(status.message().to_owned());
        }
        Ok(Err(status)) => return Renewal::Failed(tls::describe(&status)),
        Ok(Ok(response)) => response.into_inner(),
    };
    let Some(certificate) = response.certificate else {
        return Renewal::Failed("the reply holds no certificate".to_owned());
    };
    let issued = match pki::verify_issued(&certificate.certificate_chain_der, &roots, key.public_key_raw()) {
        Ok(issued) if issued.host_id == host_id => issued,
        Ok(issued) => return Renewal::Failed(format!("the new certificate is for another host ({})", issued.host_id)),
        Err(e) => return Renewal::Failed(format!("the new certificate failed a check, so nothing was saved: {e}")),
    };
    let key_pem = key.private_key_pem();
    let not_after = issued.not_after;
    match tokio::task::spawn_blocking(move || state::save(&data_dir, &key_pem, &issued, false)).await {
        Ok(Ok(_)) => Renewal::Saved(not_after),
        Ok(Err(e)) => Renewal::Failed(format!("couldn't save the new certificate: {e}")),
        Err(e) => Renewal::Failed(format!("saving the new certificate failed: {e}")),
    }
}

async fn read_gpus(source: &Arc<dyn GpuSource>) -> Result<Vec<GpuInfo>, GpuError> {
    let source = Arc::clone(source);
    tokio::task::spawn_blocking(move || source.gpus()).await.map_err(|e| GpuError(format!("GPU read failed: {e}")))?
}

/// The file saying which agent and distro versions last reported a self-test.
const SELF_TEST_MARKER: &str = "self-test-sent";

/// An Ack for one of the control plane's messages.
fn ack_for(message_id: &str) -> OpenStreamRequest {
    envelope(AgentBody::Ack(Ack { acked_message_id: message_id.to_owned() }))
}

/// Installs a downloaded update once the agent is idle: no session running, and no offer accepted in the last minute.
async fn install_when_idle(updater: Arc<Updater>, host: Arc<Host>, sessions: Shared) {
    let mut ticks = tokio::time::interval(Duration::from_secs(1));
    loop {
        ticks.tick().await;
        if !updater.is_ready() {
            continue;
        }
        let idle = sessions.lock().running().is_empty()
            && !host.cleaning()
            && !host.accepted_within(updater::OFFER_SETTLES_IN);
        let installing = Arc::clone(&updater);
        match tokio::task::spawn_blocking(move || installing.install_if_idle(idle)).await {
            Ok(Ok(true)) => return,
            Ok(Ok(false)) => {}
            Ok(Err(e)) => tracing::warn!(error = %e, "the update couldn't be installed; carrying on with this version"),
            Err(e) => tracing::warn!(error = %e, "the update's install task failed"),
        }
    }
}

/// Reads the GPUs every `every`, for the heartbeat summaries and auto-pause's GPU rule.
async fn sample(source: Arc<dyn GpuSource>, readings: Arc<Readings>, host: Arc<Host>, every: Duration) {
    let mut ticks = tokio::time::interval(every);
    ticks.set_missed_tick_behavior(MissedTickBehavior::Delay);
    let mut failing = false;
    loop {
        ticks.tick().await;
        let source = Arc::clone(&source);
        match tokio::task::spawn_blocking(move || source.read()).await {
            Ok(Ok(round)) => {
                failing = false;
                readings.record(&round);
                host.set_gpu_reading(
                    round.iter().map(|reading| u32::try_from(reading.util_pct).unwrap_or(0)).max(),
                    round.iter().filter_map(|reading| u32::try_from(reading.temp_c).ok()).max(),
                );
            }
            Ok(Err(e)) if !failing => {
                failing = true;
                tracing::warn!(error = %e, "couldn't read the GPUs; heartbeats repeat the last readings");
            }
            Ok(Err(_)) => {}
            Err(e) => tracing::warn!(error = %e, "GPU read task failed"),
        }
    }
}

struct AbortOnDrop(JoinHandle<()>);

impl Drop for AbortOnDrop {
    fn drop(&mut self) {
        self.0.abort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use agent_proto::v1::AgentPolicy;

    fn welcome(interval: Option<prost_types::Duration>, minimum: &str) -> OpenStreamResponse {
        OpenStreamResponse {
            message_id: new_message_id(),
            body: Some(ServerBody::Welcome(Welcome {
                policy: Some(AgentPolicy {
                    heartbeat_interval: interval,
                    gpu_temp_cap_c: 85,
                    max_concurrent_sessions: 1,
                }),
                minimum_agent_version: minimum.to_owned(),
                server_time: None,
                prefetch_images: vec![
                    agent_proto::v1::PrefetchImage {
                        image: format!("registry.example/job@sha256:{}", "ab".repeat(32)),
                        min_vram_mb: 4096,
                    },
                    agent_proto::v1::PrefetchImage { image: "not-pinned".to_owned(), min_vram_mb: 1 },
                    agent_proto::v1::PrefetchImage::default(),
                ],
            })),
        }
    }

    #[test]
    fn a_valid_welcome_gives_the_interval() {
        let five = prost_types::Duration { seconds: 5, nanos: 0 };
        assert_eq!(
            check_welcome(welcome(Some(five), "0.1.0")),
            Ok(Policy {
                heartbeat_interval: Duration::from_secs(5),
                gpu_temp_cap_c: 85,
                max_concurrent_sessions: 1,
                // Only a pinned image is worth fetching; the other two entries are dropped.
                prefetch_images: vec![(format!("registry.example/job@sha256:{}", "ab".repeat(32)), 4096)],
                server_time: None,
            })
        );
    }

    #[test]
    fn a_zero_or_missing_interval_is_invalid() {
        assert!(check_welcome(welcome(None, "0.1.0")).is_err());
        assert!(check_welcome(welcome(Some(prost_types::Duration::default()), "0.1.0")).is_err());
        assert!(check_welcome(welcome(Some(prost_types::Duration { seconds: -1, nanos: 0 }), "0.1.0")).is_err());
    }

    #[test]
    fn a_welcome_without_an_id_or_minimum_version_is_invalid() {
        let five = prost_types::Duration { seconds: 5, nanos: 0 };
        let mut message = welcome(Some(five), "0.1.0");
        message.message_id.clear();
        assert!(check_welcome(message).is_err());
        assert!(check_welcome(welcome(Some(five), "")).is_err());
    }

    #[test]
    fn statuses_map_to_their_retry_rules() {
        let reason = |code| match ended_by(&Status::new(code, "x"), None) {
            Outcome::Ended { reason, .. } => reason,
            _ => unreachable!(),
        };
        assert_eq!(reason(Code::Aborted), EndReason::Replaced);
        assert!(reason(Code::Unauthenticated).is_slow());
        assert!(reason(Code::PermissionDenied).is_slow());
        assert!(matches!(reason(Code::Unavailable), EndReason::Failed(_)));
        assert!(!reason(Code::Unavailable).is_slow());
        assert!(!reason(Code::Internal).is_slow());
    }
}
