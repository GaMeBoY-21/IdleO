//! `idleo-swarm`: thousands of agents in one process, for the load test (`scripts/load/`, ADR 0065). Each is a real stream as
//! the host agent opens one: its own mutual-TLS connection and client certificate, Hello, heartbeats, offers accepted, sessions
//! started, one usage report a minute, and a reconnect with the agent's own backoff when its stream ends. Nothing runs: a
//! session is "running" until it's told to stop. Never shipped, and only ever pointed at a test cluster.
//!
//! - `prepare`: makes each host an id and a certificate from the development CA, into `identities.jsonl` (what `run` reads)
//!   and `hosts.csv` (what the seed puts in the database).
//! - `run`: opens the streams at `--rate` a second and keeps them open, printing one line of JSON every ten seconds and a
//!   summary at the end.
#![forbid(unsafe_code)]

mod identities;
mod run;
mod stats;

use std::path::PathBuf;
use std::process::ExitCode;

use clap::{Parser, Subcommand};

#[derive(Parser)]
#[command(name = "idleo-swarm", about = "Thousands of agent streams from one process, for the load test")]
struct Cli {
    #[command(subcommand)]
    command: Command,
}

#[derive(Subcommand)]
enum Command {
    /// Make the hosts' ids and certificates.
    Prepare {
        /// How many hosts.
        #[arg(long)]
        hosts: u32,
        /// The development CA's intermediate certificate, PEM.
        #[arg(long)]
        ca_cert: PathBuf,
        /// Its private key, PEM, not encrypted.
        #[arg(long)]
        ca_key: PathBuf,
        /// Where `identities.jsonl` and `hosts.csv` go.
        #[arg(long)]
        out: PathBuf,
    },
    /// Open the streams and keep them open.
    Run(run::Options),
}

#[tokio::main]
async fn main() -> ExitCode {
    let result = match Cli::parse().command {
        Command::Prepare { hosts, ca_cert, ca_key, out } => identities::prepare(hosts, &ca_cert, &ca_key, &out),
        Command::Run(options) => run::run(options).await,
    };
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("idleo-swarm: {e}");
            ExitCode::FAILURE
        }
    }
}
