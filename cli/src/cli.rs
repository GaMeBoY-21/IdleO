//! The command line: every command and its flags.

use clap::{Args, Parser, Subcommand};

use crate::brand::BIN_NAME;

#[derive(Debug, Parser)]
#[command(name = BIN_NAME, version, about = "Rent a GPU by the minute, from your terminal", propagate_version = true)]
pub struct Cli {
    /// The API's address.
    #[arg(long, global = true, value_name = "URL")]
    pub api: Option<String>,

    /// Print JSON and nothing else on stdout, for scripts.
    #[arg(long, global = true)]
    pub json: bool,

    #[command(subcommand)]
    pub command: Command,
}

#[derive(Debug, Subcommand)]
pub enum Command {
    /// Sign in through the web app.
    Login(LoginArgs),
    /// Sign out, and revoke this computer's key.
    Logout,
    /// Show who's signed in.
    Whoami,
    /// Your credit: available, on hold, and the history.
    Credit(CreditArgs),
    /// What you can run, and what each takes.
    Templates(TemplatesArgs),
    /// The GPUs online now, one laptop a line: its price, speed and reliability, and the id that rents it.
    Gpus(GpusArgs),
    /// What a booking would hold and cost now, without booking it.
    Quote(BookingArgs),
    /// Book a GPU for a template, then follow it until it ends.
    Run(RunArgs),
    /// Your sessions.
    Ls(LsArgs),
    /// One session: its state, cost so far, and GPU.
    Status(SessionId),
    /// A session's logs.
    Logs(LogsArgs),
    /// Follow a session's state as it changes.
    Watch(SessionId),
    /// Stop a running session.
    Stop(StopArgs),
    /// Cancel a session that hasn't started.
    Cancel(SessionId),
    /// A session's outputs, and downloading them.
    Outputs(OutputsArgs),
    /// Rate a session that ended, from 1 to 5 stars.
    Rate(RateArgs),
    /// Report a problem with a session that ended; we look into it and may give credit back.
    Report(ReportArgs),
    /// Your reports, and what we did about each.
    Reports(PageArgs),
    /// The files you've uploaded, which a session can use again.
    Files(FilesArgs),
    /// What you've run and spent this month, day by day.
    Usage,
    /// What we've told you: sessions that ended, credit, your account.
    Notifications(NotificationsArgs),
    /// Your API keys.
    Keys(KeysArgs),
    /// Your own container images, and the check each passes before it can run.
    Images(ImagesArgs),
    /// Print this command line's reference as Markdown, for the docs site.
    #[command(hide = true)]
    Docs(DocsArgs),
}

#[derive(Debug, Args)]
pub struct DocsArgs {
    /// Print the reference as Markdown.
    #[arg(long)]
    pub markdown: bool,
}

#[derive(Debug, Args)]
pub struct LoginArgs {
    /// What to call this computer in the web app's approval page and in your key's name.
    #[arg(long, value_name = "NAME")]
    pub device_name: Option<String>,
    /// Print the link, but don't open it.
    #[arg(long)]
    pub no_browser: bool,
}

#[derive(Debug, Args)]
pub struct CreditArgs {
    #[command(subcommand)]
    pub command: Option<CreditCommand>,
}

#[derive(Debug, Subcommand)]
pub enum CreditCommand {
    /// Every movement of your credit, newest first.
    History(HistoryArgs),
}

#[derive(Debug, Args)]
pub struct HistoryArgs {
    /// How many entries.
    #[arg(long, default_value_t = 20)]
    pub limit: u32,
}

#[derive(Debug, Args)]
pub struct TemplatesArgs {
    #[command(subcommand)]
    pub command: Option<TemplatesCommand>,
}

#[derive(Debug, Subcommand)]
pub enum TemplatesCommand {
    /// One template: its inputs, questions and parameters.
    Show {
        /// The template's id, from `templates`.
        id: String,
    },
}

#[derive(Debug, Args)]
pub struct GpusArgs {
    /// Only the ones free now.
    #[arg(long)]
    pub free: bool,
    /// Only the ones that can run this template (see `templates`).
    #[arg(long = "for", value_name = "TEMPLATE")]
    pub template: Option<String>,
    /// Only this GPU, like "RTX 4060 Laptop GPU".
    #[arg(long, value_name = "NAME")]
    pub model: Option<String>,
    /// At least this much GPU memory, like 12GB.
    #[arg(long, value_name = "SIZE")]
    pub gpu_memory: Option<String>,
    /// At most this price an hour, in your currency.
    #[arg(long, value_name = "AMOUNT")]
    pub max_price: Option<String>,
    /// What comes first: the best match, the lowest price, the fastest, the most speed for the price, the most memory or the
    /// most reliable.
    #[arg(long, value_enum, default_value = "best", value_name = "ORDER")]
    pub sort: GpuOrder,
}

/// What comes first in `gpus`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, clap::ValueEnum)]
pub enum GpuOrder {
    Best,
    Price,
    Fastest,
    Value,
    Memory,
    Reliable,
}

/// What becomes of a job whose laptop goes offline (`--if-lost`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, clap::ValueEnum)]
pub enum IfLost {
    Move,
    Stop,
}

/// What to book: the same for `run` and `quote`.
#[derive(Debug, Args)]
pub struct BookingArgs {
    /// The template to run (see `templates`).
    pub template: String,
    /// An input, as `name=PATH`, `name=https://…` or `name=ID`, a file you uploaded before (see `files`); repeat it for
    /// each input. With one input, `--input PATH` alone.
    #[arg(long, short = 'i', value_name = "NAME=PATH|URL|ID")]
    pub input: Vec<String>,
    /// A parameter, as `name=value`.
    #[arg(long, value_name = "NAME=VALUE")]
    pub param: Vec<String>,
    /// A question's answer, as `question=option`.
    #[arg(long, value_name = "QUESTION=OPTION")]
    pub preset: Vec<String>,
    /// The most to spend on this session, in your currency; the template's usual budget if left out.
    #[arg(long, value_name = "AMOUNT")]
    pub max_spend: Option<String>,
    /// The highest price you'll pay, an hour, in your currency; the best GPU that fits is used if left out.
    #[arg(long, value_name = "AMOUNT")]
    pub max_price: Option<String>,
    /// The GPU to rent, by its id from `gpus`: that laptop or none, never another in its place. Left out, we pick the best
    /// one free.
    #[arg(long, value_name = "GPU_ID", requires = "gpu_price", conflicts_with = "max_price")]
    pub gpu: Option<String>,
    /// The price an hour you saw for `--gpu`. If it has changed, nothing is booked and you're told the new one.
    #[arg(long, value_name = "AMOUNT", requires = "gpu")]
    pub gpu_price: Option<String>,
    /// If the laptop goes offline: `move`, the default, carries the job on from its last checkpoint on a similar one at
    /// the same price or less; `stop` ends there and keeps what was saved, for a job that must never run twice.
    #[arg(long, value_enum, value_name = "WHAT")]
    pub if_lost: Option<IfLost>,
    /// The job does no harm run twice: if the laptop goes offline before it saved a checkpoint, start it again from the
    /// beginning on another. Without this, such a job ends there.
    #[arg(long)]
    pub restartable: bool,
    /// GPU memory, like 12GB, when the template asks.
    #[arg(long, value_name = "SIZE")]
    pub gpu_memory: Option<String>,
    /// The longest it may run, like 90m or 2h.
    #[arg(long, value_name = "DURATION")]
    pub max_runtime: Option<String>,
    /// Your own image to run, by its id from `images` (for `custom-image`): checked and ready.
    #[arg(long, value_name = "IMAGE_ID")]
    pub image: Option<String>,
    /// What the job reaches on the internet: `packages`, the default (the package and model sites, and your links'
    /// sites), or `none` (only your links' sites).
    #[arg(long, value_enum, value_name = "WHAT")]
    pub internet: Option<Internet>,
    /// One more site the job may reach, as `example.org`, or `*.example.org` for its names one level down; repeat it, up
    /// to 10.
    #[arg(long = "allow-site", value_name = "NAME")]
    pub allow_site: Vec<String>,
    /// One of your saved secrets the job gets, by its name (save it in the web app: Account, Secrets), as the file
    /// /run/secrets/NAME; repeat it, up to 10. The laptop's owner could read it while the job runs.
    #[arg(long = "secret", value_name = "NAME")]
    pub secret: Vec<String>,
    /// The same, and as the variable NAME too, where most libraries look for a token.
    #[arg(long = "secret-variable", value_name = "NAME")]
    pub secret_variable: Vec<String>,
}

/// What a job reaches on the internet (`--internet`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, clap::ValueEnum)]
pub enum Internet {
    Packages,
    None,
}

#[derive(Debug, Args)]
pub struct RunArgs {
    #[command(flatten)]
    pub booking: BookingArgs,
    /// Book and print the session's id, without following it.
    #[arg(long)]
    pub detach: bool,
}

#[derive(Debug, Args)]
pub struct RateArgs {
    /// The session's id.
    pub id: String,
    /// How it went, from 1 to 5.
    #[arg(value_parser = clap::value_parser!(u8).range(1..=5))]
    pub stars: u8,
    /// A few words about it, which only we read.
    #[arg(long)]
    pub comment: Option<String>,
    /// A quick tag; repeat it for more. Good ones go with 4 or 5 stars, problems with 1 to 3. Left out, the tags it had
    /// that still fit are kept.
    #[arg(long = "tag", value_enum, value_name = "TAG")]
    pub tags: Vec<RatingTag>,
}

/// The quick tags of a rating (ADR 0028).
#[derive(Debug, Clone, Copy, PartialEq, Eq, clap::ValueEnum)]
pub enum RatingTag {
    Fast,
    Stable,
    StartedQuickly,
    AsDescribed,
    Slow,
    Disconnected,
    SlowToStart,
    NotAsDescribed,
}

impl RatingTag {
    /// The API's word for it.
    #[must_use]
    pub fn code(self) -> &'static str {
        match self {
            Self::Fast => "fast",
            Self::Stable => "stable",
            Self::StartedQuickly => "started-quickly",
            Self::AsDescribed => "as-described",
            Self::Slow => "slow",
            Self::Disconnected => "disconnected",
            Self::SlowToStart => "slow-to-start",
            Self::NotAsDescribed => "not-as-described",
        }
    }
}

#[derive(Debug, Args)]
pub struct ReportArgs {
    /// The session's id.
    pub id: String,
    /// What went wrong.
    #[arg(long, value_enum)]
    pub reason: ReportReason,
    /// What happened, in your words.
    #[arg(long)]
    pub details: Option<String>,
}

/// What can be wrong with a session (ADR 0028).
#[derive(Debug, Clone, Copy, PartialEq, Eq, clap::ValueEnum)]
pub enum ReportReason {
    DidntStart,
    Failed,
    Slow,
    HostStopped,
    WrongOutput,
    ChargedWrong,
    Other,
}

impl ReportReason {
    /// The API's word for it.
    #[must_use]
    pub fn code(self) -> &'static str {
        match self {
            Self::DidntStart => "didnt_start",
            Self::Failed => "failed",
            Self::Slow => "slow",
            Self::HostStopped => "host_stopped",
            Self::WrongOutput => "wrong_output",
            Self::ChargedWrong => "charged_wrong",
            Self::Other => "other",
        }
    }
}

#[derive(Debug, Args)]
pub struct PageArgs {
    /// How many, newest first.
    #[arg(long, default_value_t = 20)]
    pub limit: u32,
}

#[derive(Debug, Args)]
pub struct FilesArgs {
    #[command(subcommand)]
    pub command: Option<FilesCommand>,
    /// How many, newest first.
    #[arg(long, default_value_t = 20)]
    pub limit: u32,
}

#[derive(Debug, Subcommand)]
pub enum FilesCommand {
    /// One upload, and every file in it.
    Show {
        /// The file's id, from `files`.
        id: String,
    },
    /// Delete an upload. Sessions that already used it keep their outputs.
    Delete {
        /// The file's id, from `files`.
        id: String,
    },
}

#[derive(Debug, Args)]
pub struct NotificationsArgs {
    /// How many, newest first.
    #[arg(long, default_value_t = 20)]
    pub limit: u32,
    /// Mark the ones shown, and everything older, as read.
    #[arg(long)]
    pub read: bool,
}

#[derive(Debug, Args)]
pub struct LsArgs {
    /// Include sessions that have ended.
    #[arg(long)]
    pub all: bool,
    /// Only sessions in this state, like running.
    #[arg(long, value_name = "STATE")]
    pub state: Option<String>,
    /// How many sessions.
    #[arg(long, default_value_t = 20)]
    pub limit: u32,
}

#[derive(Debug, Args)]
pub struct SessionId {
    /// The session's id.
    pub id: String,
}

#[derive(Debug, Args)]
pub struct LogsArgs {
    /// The session's id.
    pub id: String,
    /// Keep following until the session has ended.
    #[arg(long, short = 'f')]
    pub follow: bool,
}

#[derive(Debug, Args)]
pub struct StopArgs {
    /// The session's id.
    pub id: String,
    /// Stop at once, without the minute a job is given to finish what it's doing, and without saving its outputs.
    #[arg(long)]
    pub no_checkpoint: bool,
}

#[derive(Debug, Args)]
pub struct OutputsArgs {
    /// The session's id.
    pub id: String,
    /// Download the outputs into this folder; a partly downloaded file carries on.
    #[arg(long, value_name = "DIR")]
    pub download: Option<std::path::PathBuf>,
}

#[derive(Debug, Args)]
pub struct KeysArgs {
    #[command(subcommand)]
    pub command: Option<KeysCommand>,
}

#[derive(Debug, Subcommand)]
pub enum KeysCommand {
    /// Make a new full key, approved in the web app like a sign-in.
    Create {
        /// What to call it; shown as "CLI on NAME".
        #[arg(long)]
        name: String,
    },
    /// Revoke a key by its id.
    Revoke {
        /// The key's id, from `keys`.
        id: String,
    },
}

#[derive(Debug, Args)]
pub struct ImagesArgs {
    #[command(subcommand)]
    pub command: Option<ImagesCommand>,
}

#[derive(Debug, Subcommand)]
pub enum ImagesCommand {
    /// Check an image so you can run it: a tag or a digest, like `ghcr.io/you/train:v3`. Needs a verified PAN.
    Submit {
        /// The image's reference.
        reference: String,
        /// A private registry's user name; its read-only token comes from `IDLEO_REGISTRY_TOKEN` or `--token-stdin`.
        #[arg(long)]
        username: Option<String>,
        /// Read the registry's token from standard input instead of `IDLEO_REGISTRY_TOKEN`.
        #[arg(long)]
        token_stdin: bool,
        /// Wait for the check, showing its progress, then print what it found.
        #[arg(long)]
        wait: bool,
    },
    /// One image: its check, what it found, and its warnings.
    Show {
        /// The image's id, from `images`.
        id: String,
        /// Wait until its check is done.
        #[arg(long)]
        wait: bool,
    },
    /// The known vulnerabilities its check found, most severe first.
    Vulnerabilities {
        /// The image's id, from `images`.
        id: String,
        /// How many to list; `--json` has them all.
        #[arg(long, default_value_t = 50)]
        limit: usize,
    },
    /// Remove an image, and its registry token unless another of your images uses it.
    Remove {
        /// The image's id, from `images`.
        id: String,
    },
}

#[cfg(test)]
mod tests {
    use clap::CommandFactory;

    use super::*;

    #[test]
    fn the_command_line_is_well_formed() {
        Cli::command().debug_assert();
    }

    #[test]
    fn the_command_is_called_by_the_one_constant() {
        assert_eq!(Cli::command().get_name(), BIN_NAME);
    }

    #[test]
    fn the_binary_is_named_by_the_same_constant() {
        // Line by line, so a Windows checkout's CRLF endings don't matter.
        let lines: Vec<&str> = include_str!("../Cargo.toml").lines().collect();
        let named = format!("name = \"{BIN_NAME}\"");
        assert!(
            lines.windows(2).any(|pair| pair[0] == named && pair[1] == "path = \"src/main.rs\""),
            "Cargo.toml's [[bin]]"
        );
    }

    #[test]
    fn run_takes_repeated_inputs_and_parameters() {
        let cli = Cli::try_parse_from([
            "idleo",
            "run",
            "fine-tune-simulated",
            "--input",
            "model=./m",
            "--input",
            "data=./d.jsonl",
            "--param",
            "epochs=3",
            "--preset",
            "quality=quick",
            "--max-spend",
            "50",
            "--detach",
        ])
        .unwrap();
        let Command::Run(run) = cli.command else { panic!("not run") };
        assert_eq!(run.booking.template, "fine-tune-simulated");
        assert_eq!(run.booking.input, ["model=./m", "data=./d.jsonl"]);
        assert_eq!(run.booking.param, ["epochs=3"]);
        assert_eq!(run.booking.preset, ["quality=quick"]);
        assert_eq!(run.booking.max_spend.as_deref(), Some("50"));
        assert!(run.detach);
    }

    #[test]
    fn global_flags_work_after_the_command() {
        let cli = Cli::try_parse_from(["idleo", "ls", "--json", "--api", "https://x.example", "--all"]).unwrap();
        assert!(cli.json && cli.api.as_deref() == Some("https://x.example"));
    }

    #[test]
    fn a_rating_is_one_to_five_and_a_report_names_what_was_wrong() {
        assert!(Cli::try_parse_from(["idleo", "rate", "id", "5", "--comment", "fast"]).is_ok());
        assert!(Cli::try_parse_from(["idleo", "rate", "id", "6"]).is_err());
        let cli =
            Cli::try_parse_from(["idleo", "rate", "id", "5", "--tag", "fast", "--tag", "started-quickly"]).unwrap();
        let Command::Rate(rate) = cli.command else { panic!("not rate") };
        assert_eq!(rate.tags.iter().map(|tag| tag.code()).collect::<Vec<_>>(), ["fast", "started-quickly"]);
        assert!(Cli::try_parse_from(["idleo", "rate", "id", "5", "--tag", "rude"]).is_err());
        assert!(Cli::try_parse_from(["idleo", "report", "id"]).is_err(), "a report needs its reason");
        let cli = Cli::try_parse_from(["idleo", "report", "id", "--reason", "wrong-output"]).unwrap();
        let Command::Report(report) = cli.command else { panic!("not report") };
        assert_eq!(report.reason.code(), "wrong_output");
    }

    #[test]
    fn a_missing_template_is_a_usage_error() {
        assert!(Cli::try_parse_from(["idleo", "run"]).is_err());
    }
}
