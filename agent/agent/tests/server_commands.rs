//! No command from the server can run another program on a host's laptop (ADR 0094). Three things hold that, and a
//! change to any of them fails here until someone has looked at it:
//!
//! 1. the messages the server may send are a known list, each with what it can do to the laptop;
//! 2. every place the Windows app's programs start a process is a known list, with fixed programs;
//! 3. what changes the programs themselves is signed by the release key, which no server holds (`updater`'s tests).

use std::collections::BTreeSet;
use std::path::Path;

/// `OpenStreamResponse`'s body, and what each message can do to the laptop.
const COMMANDS: &[(&str, &str)] = &[
    ("welcome", "policy numbers, the oldest agent allowed and job images to download into the sandbox"),
    ("offer", "asks whether a job would be taken"),
    ("start_session", "a job: an image by digest, run inside the sandbox, never on Windows"),
    ("lease_renew", "a later end for that job"),
    ("stop_session", "ends it"),
    ("update_agent", "new programs: only a manifest signed by the release key, only newer, every file by its hash"),
    ("ack", "what arrived"),
    ("refresh_credentials", "new storage links for a job"),
    ("host_status", "words and figures to show"),
    ("speed_test_grant", "storage links to measure the line with"),
    ("run_self_test", "the app's own checks"),
    ("update_blocklist", "a list signed by the release key: what a job may not run"),
    ("update_host_minimums", "a list signed by the release key: the oldest Windows and drivers"),
    ("input_pieces", "more of a job's files to copy into its folder, through its read link, each checked by its hash"),
];

/// Every process the app's programs start: the file, and what names the program.
const STARTS: &[(&str, &str)] = &[
    ("agent/src/link.rs", "\"hostname\""),
    ("agent/src/runner/container.rs", "\"docker\""),
    ("agent/src/runner/container.rs", "\"wsl.exe\""),
    // Opens a web page's address only (browser::is_web_address).
    ("release/src/browser.rs", "program"),
    // The uninstaller's cleanup of our own folder.
    ("release/src/install.rs", "\"cmd\""),
    // The `Runner` behind `wsl.exe`, the new version's self-test and diagnostics' fixed commands.
    ("release/src/wsl.rs", "program"),
    ("launcher/src/app.rs", "layout.launcher()"),
    ("launcher/src/app.rs", "&copy"),
    ("launcher/src/supervise.rs", "program"),
    ("setup/src/windows_system.rs", "\"explorer\""),
    ("setup/src/windows_system.rs", "\"pnputil\""),
    ("setup/src/windows_system.rs", "\"reg\""),
    ("setup/src/windows_system.rs", "\"shutdown\""),
    ("setup/src/windows_system.rs", "agent"),
    ("setup/src/windows_system.rs", "self.layout().launcher()"),
    ("tray/src/app.rs", "\"explorer\""),
    ("tray/src/app.rs", "self.layout.launcher()"),
];

fn workspace() -> &'static Path {
    Path::new(env!("CARGO_MANIFEST_DIR")).parent().expect("the agent workspace")
}

#[test]
fn the_server_can_send_only_these() {
    let proto = workspace().join("../proto/gpu/agent/v1/agent_gateway.proto");
    let text = std::fs::read_to_string(proto).expect("the protocol");
    let message = text.split("message OpenStreamResponse {").nth(1).expect("OpenStreamResponse");
    let body = message.split("oneof body {").nth(1).and_then(|rest| rest.split('}').next()).expect("its body");
    let found: Vec<&str> = body
        .lines()
        .map(str::trim)
        .filter(|line| !line.starts_with("//") && line.contains('='))
        .filter_map(|line| line.split_whitespace().nth(1))
        .collect();
    let listed: Vec<&str> = COMMANDS.iter().map(|(name, _)| *name).collect();
    assert_eq!(found, listed, "a new message from the server: say here what it can do to the laptop");
}

fn sources(folder: &Path, found: &mut Vec<std::path::PathBuf>) {
    for entry in std::fs::read_dir(folder).expect("a source folder") {
        let path = entry.expect("an entry").path();
        if path.is_dir() {
            sources(&path, found);
        } else if path.extension().is_some_and(|e| e == "rs") {
            found.push(path);
        }
    }
}

#[test]
fn the_app_starts_only_these_programs() {
    let mut found = BTreeSet::new();
    for crate_ in ["agent", "agent-windows", "brand", "jobcore", "launcher", "release", "setup", "tray"] {
        let mut files = Vec::new();
        sources(&workspace().join(crate_).join("src"), &mut files);
        for file in files {
            let text = std::fs::read_to_string(&file).expect("a source file");
            let name = file.strip_prefix(workspace()).expect("inside").to_string_lossy().replace('\\', "/");
            // Windows' other ways to start a program aren't used at all.
            for other in ["CreateProcess", "ShellExecute", "WinExec"] {
                assert!(!text.contains(other), "{name} uses {other}");
            }
            for call in text.split("Command::new(").skip(1) {
                let mut depth = 0;
                let program: String = call
                    .chars()
                    .take_while(|&c| {
                        depth += i32::from(c == '(') - i32::from(c == ')');
                        depth >= 0
                    })
                    .collect();
                found.insert((name.clone(), program));
            }
        }
    }
    let listed: BTreeSet<(String, String)> =
        STARTS.iter().map(|(file, program)| ((*file).to_owned(), (*program).to_owned())).collect();
    assert_eq!(found, listed, "a new process: it must run nothing the server names, then list it here");
}
