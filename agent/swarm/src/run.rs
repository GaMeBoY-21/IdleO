//! The streams themselves.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use agent_proto::v1::agent_gateway_service_client::AgentGatewayServiceClient;
use agent_proto::v1::open_stream_request::Body;
use agent_proto::v1::open_stream_response::Body as ServerBody;
use agent_proto::v1::{
    Ack, GpuInfo, GpuTelemetry, Heartbeat, Hello, OfferReply, OpenStreamRequest, OperatingSystem, OutOfDate,
    RunningSession, SessionState, SessionStatus, StartSession, UsageReport,
};
use idleo_agent::backoff::{Backoff, full_jitter};
use idleo_agent::tls::{Dialer, Target, client_config};
use rustls::RootCertStore;
use rustls::pki_types::pem::PemObject;
use rustls::pki_types::{CertificateDer, ServerName};
use tokio::sync::{mpsc, watch};
use tokio_stream::wrappers::ReceiverStream;
use uuid::Uuid;

use crate::identities::{Host, Identities};
use crate::stats::Stats;

const MINUTE: Duration = Duration::from_secs(60);
/// As the agent's own (`Timing::default`): the first retry within a second, the last within a minute.
const BACKOFF: (Duration, Duration) = (Duration::from_secs(1), Duration::from_secs(60));

/// What to open and for how long.
#[derive(Debug, Clone, clap::Args)]
pub struct Options {
    /// The control plane's agent port, `host:port`.
    #[arg(long)]
    server: String,
    /// The name on the control plane's certificate, when it isn't the host dialled.
    #[arg(long, default_value = "localhost")]
    server_name: String,
    /// The root certificate to trust, PEM.
    #[arg(long)]
    ca: PathBuf,
    /// What `prepare` wrote.
    #[arg(long)]
    identities: PathBuf,
    /// How many of them to connect; all when left out.
    #[arg(long)]
    hosts: Option<usize>,
    /// How many new streams a second.
    #[arg(long, default_value_t = 200)]
    rate: u32,
    /// How long to stay connected, in seconds.
    #[arg(long)]
    seconds: u64,
}

struct Swarm {
    target: Target,
    roots: Arc<RootCertStore>,
    identities: Identities,
    stats: Stats,
}

/// Opens the streams and keeps them open until the time is up or it's interrupted, then prints the summary.
pub async fn run(options: Options) -> Result<(), String> {
    let (host, port) = options.server.rsplit_once(':').ok_or("--server is host:port")?;
    let port: u16 = port.parse().map_err(|_| "--server is host:port")?;
    let mut roots = RootCertStore::empty();
    let root = CertificateDer::from_pem_file(&options.ca).map_err(|e| format!("{}: {e}", options.ca.display()))?;
    roots.add(root).map_err(|e| e.to_string())?;
    let swarm = Arc::new(Swarm {
        target: Target {
            dialer: Dialer::tcp(host.to_owned(), port),
            server_name: ServerName::try_from(options.server_name.clone()).map_err(|e| e.to_string())?,
            authority: format!("{}:{port}", options.server_name),
        },
        roots: Arc::new(roots),
        identities: Identities::read(&options.identities)?,
        stats: Stats::default(),
    });
    let count = options.hosts.unwrap_or(usize::MAX).min(swarm.identities.hosts.len());
    let started = Instant::now();
    let (stop, stopping) = watch::channel(false);

    let opening = {
        let (swarm, stopping) = (Arc::clone(&swarm), stopping.clone());
        tokio::spawn(async move {
            let mut gap = tokio::time::interval(Duration::from_secs(1) / options.rate.max(1));
            for index in 0..count {
                gap.tick().await;
                if *stopping.borrow() {
                    return;
                }
                tokio::spawn(stay_connected(Arc::clone(&swarm), index, stopping.clone()));
            }
        })
    };
    let mut lines = tokio::time::interval(Duration::from_secs(10));
    let end = tokio::time::sleep(Duration::from_secs(options.seconds));
    tokio::pin!(end);
    loop {
        tokio::select! {
            _ = lines.tick() => print(&swarm, started),
            () = &mut end => break,
            _ = tokio::signal::ctrl_c() => break,
        }
    }
    print(&swarm, started);
    let _ = stop.send(true);
    let _ = opening.await;
    tokio::time::sleep(Duration::from_secs(1)).await;
    Ok(())
}

fn print(swarm: &Swarm, started: Instant) {
    println!("{}", serde_json::to_string(&swarm.stats.line(started.elapsed())).unwrap_or_default());
}

/// One host: connected, and connected again whenever its stream ends, waiting as the agent waits.
async fn stay_connected(swarm: Arc<Swarm>, index: usize, mut stopping: watch::Receiver<bool>) {
    let mut backoff = Backoff::new(BACKOFF.0, BACKOFF.1);
    let mut sessions = HashMap::new();
    loop {
        let host = &swarm.identities.hosts[index];
        let dialled = Instant::now();
        let welcomed = tokio::select! {
            welcomed = stream(&swarm, host, &mut sessions, dialled) => welcomed,
            _ = stopping.changed() => return,
        };
        if welcomed {
            swarm.stats.lost.fetch_add(1, Ordering::Relaxed);
            backoff.reset();
        } else {
            swarm.stats.refused.fetch_add(1, Ordering::Relaxed);
        }
        tokio::select! {
            () = tokio::time::sleep(full_jitter(backoff.next_ceiling())) => {}
            _ = stopping.changed() => return,
        }
    }
}

/// A session this host is running.
struct Job {
    attempt: i32,
    minute_index: i32,
    next_minute: tokio::time::Instant,
}

/// The stream's sending half, remembering what still needs an ack.
struct Outbound<'a> {
    stats: &'a Stats,
    requests: mpsc::Sender<OpenStreamRequest>,
    waiting: HashMap<String, Instant>,
}

impl Outbound<'_> {
    async fn send(&mut self, body: Body, acked: bool) -> bool {
        let message_id = Uuid::now_v7().to_string();
        if acked {
            self.waiting.insert(message_id.clone(), Instant::now());
            self.stats.unacked.fetch_add(1, Ordering::Relaxed);
        }
        self.requests.send(OpenStreamRequest { message_id, body: Some(body) }).await.is_ok()
    }

    async fn status(&mut self, session_id: &str, attempt: i32, state: SessionState) -> bool {
        let status = SessionStatus {
            session_id: session_id.to_owned(),
            attempt,
            state: state.into(),
            ..SessionStatus::default()
        };
        self.send(Body::SessionStatus(status), true).await
    }

    fn acked(&mut self, message_id: &str) {
        if let Some(sent) = self.waiting.remove(message_id) {
            self.stats.unacked.fetch_sub(1, Ordering::Relaxed);
            self.stats.ack.record(sent.elapsed());
        }
    }
}

impl Drop for Outbound<'_> {
    fn drop(&mut self) {
        self.stats.unacked.fetch_sub(i64::try_from(self.waiting.len()).unwrap_or(0), Ordering::Relaxed);
    }
}

/// Counts an open stream for as long as it's held.
struct Open<'a>(&'a Stats);

impl Drop for Open<'_> {
    fn drop(&mut self) {
        self.0.connected.fetch_sub(1, Ordering::Relaxed);
    }
}

/// One stream, from dialling to its end: whether it was welcomed.
async fn stream(swarm: &Swarm, host: &Host, jobs: &mut HashMap<String, Job>, dialled: Instant) -> bool {
    let Ok(config) = swarm
        .identities
        .of(host)
        .and_then(|identity| client_config(&swarm.roots, Some(identity)).map_err(|e| e.to_string()))
    else {
        return false;
    };
    let Ok(channel) = swarm.target.connect(config).await else { return false };
    let (requests, receiver) = mpsc::channel(16);
    let mut out = Outbound { stats: &swarm.stats, requests, waiting: HashMap::new() };
    if !out.send(Body::Hello(hello(host, jobs)), false).await {
        return false;
    }
    let mut client = AgentGatewayServiceClient::new(channel);
    let Ok(answer) = client.open_stream(ReceiverStream::new(receiver)).await else { return false };
    let mut inbound = answer.into_inner();
    let Ok(Some(first)) = inbound.message().await else { return false };
    let Some(ServerBody::Welcome(welcome)) = first.body else { return false };
    swarm.stats.welcome.record(dialled.elapsed());
    swarm.stats.opened();
    let _open = Open(&swarm.stats);
    let every = welcome
        .policy
        .and_then(|policy| policy.heartbeat_interval)
        .and_then(|interval| Duration::try_from(interval).ok())
        .unwrap_or(Duration::from_secs(5));
    let mut heartbeats = tokio::time::interval_at(tokio::time::Instant::now() + every, every);
    let mut minutes = tokio::time::interval(Duration::from_secs(1));
    loop {
        let alive = tokio::select! {
            _ = heartbeats.tick() => {
                swarm.stats.heartbeats.fetch_add(1, Ordering::Relaxed);
                out.send(Body::Heartbeat(heartbeat(host, jobs)), false).await
            }
            _ = minutes.tick(), if !jobs.is_empty() => report_minutes(&mut out, jobs).await,
            message = inbound.message() => match message {
                Ok(Some(message)) => answer_to(&mut out, jobs, &message.message_id, message.body).await,
                _ => false,
            },
        };
        if !alive {
            return true;
        }
    }
}

async fn answer_to(
    out: &mut Outbound<'_>,
    jobs: &mut HashMap<String, Job>,
    message_id: &str,
    body: Option<ServerBody>,
) -> bool {
    let ack = || Body::Ack(Ack { acked_message_id: message_id.to_owned() });
    match body {
        Some(ServerBody::Ack(acked)) => {
            out.acked(&acked.acked_message_id);
            true
        }
        Some(ServerBody::Offer(offer)) => {
            out.stats.offers.fetch_add(1, Ordering::Relaxed);
            let reply = OfferReply { offer_id: offer.offer_id, accepted: true, ..OfferReply::default() };
            out.send(Body::OfferReply(reply), true).await
        }
        Some(ServerBody::StartSession(start)) => out.send(ack(), false).await && begin(out, jobs, &start).await,
        Some(ServerBody::StopSession(stop)) => {
            let running = jobs.remove(&stop.session_id).is_some();
            if running {
                out.stats.running.fetch_sub(1, Ordering::Relaxed);
            }
            out.send(ack(), false).await
                && (!running || out.status(&stop.session_id, stop.attempt, SessionState::Stopped).await)
        }
        Some(
            ServerBody::HostStatus(_)
            | ServerBody::UpdateAgent(_)
            | ServerBody::UpdateBlocklist(_)
            | ServerBody::UpdateHostMinimums(_)
            | ServerBody::RefreshCredentials(_)
            | ServerBody::RunSelfTest(_),
        ) => out.send(ack(), false).await,
        _ => true,
    }
}

async fn begin(out: &mut Outbound<'_>, jobs: &mut HashMap<String, Job>, start: &StartSession) -> bool {
    let job = Job {
        attempt: start.attempt,
        minute_index: start.minute_index_base.unwrap_or(0),
        next_minute: tokio::time::Instant::now() + MINUTE,
    };
    if jobs.insert(start.session_id.clone(), job).is_none() {
        out.stats.running.fetch_add(1, Ordering::Relaxed);
    }
    out.status(&start.session_id, start.attempt, SessionState::Preparing).await
        && out.status(&start.session_id, start.attempt, SessionState::Running).await
}

/// One usage report for each whole minute that has ended, as the agent sends them.
async fn report_minutes(out: &mut Outbound<'_>, jobs: &mut HashMap<String, Job>) -> bool {
    let now = tokio::time::Instant::now();
    for (session_id, job) in jobs.iter_mut().filter(|(_, job)| job.next_minute <= now) {
        let report = UsageReport {
            session_id: session_id.clone(),
            attempt: job.attempt,
            minute_index: Some(job.minute_index),
            gpu_seconds: 60,
            avg_util_pct: 90,
            behaviour_reported: true,
            avg_memory_pct: 70,
            gpu_power_w: Some(80),
            ..UsageReport::default()
        };
        job.minute_index += 1;
        job.next_minute += MINUTE;
        out.stats.usage.fetch_add(1, Ordering::Relaxed);
        if !out.send(Body::UsageReport(report), true).await {
            return false;
        }
    }
    true
}

fn running(jobs: &HashMap<String, Job>) -> Vec<RunningSession> {
    jobs.iter()
        .map(|(session_id, job)| RunningSession {
            session_id: session_id.clone(),
            attempt: job.attempt,
            state: SessionState::Running.into(),
            ..RunningSession::default()
        })
        .collect()
}

fn hello(host: &Host, jobs: &HashMap<String, Job>) -> Hello {
    Hello {
        agent_version: idleo_agent::AGENT_VERSION.to_owned(),
        os: OperatingSystem::Windows.into(),
        os_version: "Windows 11 (load test)".to_owned(),
        gpus: vec![GpuInfo {
            uuid: host.gpu.clone(),
            name: host.model.clone(),
            vram_mb: host.vram_mb,
            driver_version: "577.00".to_owned(),
            cuda_driver_version: "12.9".to_owned(),
            compute_capability: "8.9".to_owned(),
        }],
        running_sessions: running(jobs),
        free_disk_mb: Some(400_000),
        blocklist_version: String::new(),
        machine: None,
        host_minimums_version: String::new(),
    }
}

fn heartbeat(host: &Host, jobs: &HashMap<String, Job>) -> Heartbeat {
    Heartbeat {
        gpus: vec![GpuTelemetry {
            uuid: host.gpu.clone(),
            temp_c: 61,
            util_pct: if jobs.is_empty() { 0 } else { 90 },
            vram_used_mb: 900,
            power_w: Some(80),
        }],
        net_up_kbps: 1_000,
        owner_active: false,
        sessions: running(jobs),
        free_disk_mb: Some(400_000),
        cached_images: Vec::new(),
        out_of_date: OutOfDate::Unspecified.into(),
        mirrored_network: false,
        machine: None,
        windows_restart_pending: false,
        too_hot: false,
        failed_checks: Vec::new(),
    }
}
