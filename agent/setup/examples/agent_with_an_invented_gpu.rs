//! The agent, told its one GPU is invented (`--fake-gpu`, a development switch the agent has always had): what the Windows life
//! test (`tests/windows_life.rs`) puts in an app zip as `idleo-hostd.exe` and `idleo-agent.exe`, because GitHub's Windows
//! machines have no NVIDIA card and the agent rightly won't start without one. Everything else is the agent's own code. Never
//! part of a release: `scripts/release/` zips the real programs.
#![forbid(unsafe_code)]
#![cfg_attr(windows, windows_subsystem = "windows")]

use std::ffi::OsString;

fn main() -> std::process::ExitCode {
    let mut args: Vec<OsString> = std::env::args_os().collect();
    let hostd = args.first().is_some_and(|name| name.to_string_lossy().contains(idleo_release::paths::HOSTD_EXE));
    if hostd {
        // As `idleo-hostd` itself does.
        let log = idleo_release::paths::Layout::for_user().logs().join("hostd.log");
        args.splice(1..1, ["--log-file".into(), log.into_os_string(), "run".into()]);
    }
    args.push("--fake-gpu".into());
    idleo_agent::app::main(args)
}
