//! What a job is given of the GPU, and that nothing is left on it for the next one (ADR 0081).
//!
//! **What it's given.** `nerdctl --gpus all` gives a container whatever NVIDIA's own description of this machine's GPU (a CDI
//! specification, from `nvidia-ctk cdi generate`) says. On WSL that should be one device, `/dev/dxg`, and the driver's files.
//! The runner makes the description itself for each container and [`narrow`]s it to exactly that, with every file read-only, so
//! a newer toolkit or driver that describes more gives a job no more.
//!
//! **What is left on it.** A file says the GPU may hold a session's data, written before its container is made and deleted only
//! once the scrub (`agent/distro/gpu-scrub/`) has written zeros over the GPU's free memory. It's on the distribution's disk, so
//! a runner or a laptop that restarts in between still knows.

use serde_json::{Map, Value};

/// The kind and the one device `--gpus all` asks for.
pub const KIND: &str = "nvidia.com/gpu";
/// The one device a GPU job needs on WSL.
pub const DEVICE: &str = "/dev/dxg";
/// Where WSL puts the Windows driver's Linux files, and the only place a GPU job's files may come from.
const DRIVER_FILES: &str = "/usr/lib/wsl/";
/// The toolkit's own hooks a WSL job needs: links to the driver's files, and the dynamic linker's cache.
const HOOKS: [&str; 4] =
    ["create-symlinks", "update-ldcache", "enable-cuda-compat", "disable-device-node-modification"];
/// The folder of the narrowed description, memory-backed, which `nerdctl` is told to read in place of the toolkit's.
pub const CDI_FOLDER: &str = "/run/idleo/cdi";

/// NVIDIA's description, cut down.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Narrowed {
    /// The specification, as `nerdctl` reads it.
    pub spec: String,
    /// How many of the driver's files the job sees.
    pub files: usize,
    /// What was described and isn't given: devices, files from elsewhere, hooks.
    pub dropped: Vec<String>,
}

fn list<'a>(edits: &'a Value, key: &str) -> impl Iterator<Item = &'a Value> {
    edits.get(key).and_then(Value::as_array).into_iter().flatten()
}

fn text<'a>(value: &'a Value, key: &str) -> &'a str {
    value.get(key).and_then(Value::as_str).unwrap_or_default()
}

/// Cuts NVIDIA's description down to [`DEVICE`] and the driver's files, read-only.
///
/// # Errors
/// If it isn't a description of a GPU on WSL: it has no [`DEVICE`], or none of the driver's files.
pub fn narrow(described: &str) -> Result<Narrowed, String> {
    let described: Value =
        serde_json::from_str(described).map_err(|e| format!("NVIDIA's description of the GPU can't be read: {e}"))?;
    let none = Value::Null;
    let common = described.get("containerEdits").unwrap_or(&none);
    let all = list(&described, "devices").find(|device| text(device, "name") == "all");
    let device = all.and_then(|device| device.get("containerEdits")).unwrap_or(&none);
    let mut dropped = Vec::new();
    let mut has_device = false;
    let mut mounts = Vec::new();
    let mut hooks = Vec::new();
    for edits in [device, common] {
        for node in list(edits, "deviceNodes") {
            if text(node, "path") == DEVICE && matches!(text(node, "hostPath"), "" | DEVICE) {
                has_device = true;
            } else {
                dropped.push(text(node, "path").to_owned());
            }
        }
        for mount in list(edits, "mounts") {
            let (from, to) = (text(mount, "hostPath"), text(mount, "containerPath"));
            let ours = |path: &str| path.starts_with(DRIVER_FILES) && !path.split('/').any(|part| part == "..");
            if ours(from) && to.starts_with('/') && !to.split('/').any(|part| part == "..") {
                mounts.push(serde_json::json!({
                    "hostPath": from, "containerPath": to, "options": ["ro", "nosuid", "nodev", "rbind", "rprivate"],
                }));
            } else {
                dropped.push(from.to_owned());
            }
        }
        for hook in list(edits, "hooks") {
            let program = text(hook, "path").rsplit('/').next().unwrap_or_default();
            let known = matches!(program, "nvidia-cdi-hook" | "nvidia-ctk")
                && list(hook, "args").filter_map(Value::as_str).any(|arg| HOOKS.contains(&arg));
            if known { hooks.push(hook.clone()) } else { dropped.push(format!("the hook {program}")) }
        }
    }
    if !has_device {
        return Err(format!("NVIDIA's description of the GPU has no {DEVICE}"));
    }
    if mounts.is_empty() {
        return Err("NVIDIA's description of the GPU names none of the driver's files".to_owned());
    }
    let files = mounts.len();
    let mut edits = Map::new();
    edits.insert("env".to_owned(), serde_json::json!(["NVIDIA_VISIBLE_DEVICES=void"]));
    edits.insert("mounts".to_owned(), Value::Array(mounts));
    if !hooks.is_empty() {
        edits.insert("hooks".to_owned(), Value::Array(hooks));
    }
    let spec = serde_json::json!({
        "cdiVersion": described.get("cdiVersion").cloned().unwrap_or_else(|| Value::from("0.5.0")),
        "kind": KIND,
        "devices": [{ "name": "all", "containerEdits": { "deviceNodes": [{ "path": DEVICE }] } }],
        "containerEdits": edits,
    });
    Ok(Narrowed { spec: spec.to_string(), files, dropped })
}

/// What a container that had the GPU saw of it: the devices in its `/dev` beyond the ones every container has, and any of the
/// driver's files it could write to. Both are empty when it was given only what [`narrow`] left.
#[must_use]
pub fn beyond_the_gpu(devices: &str, mounts: &str) -> Vec<String> {
    const EVERY: [&str; 15] = [
        "console", "core", "fd", "full", "mqueue", "null", "ptmx", "pts", "random", "shm", "stderr", "stdin", "stdout",
        "tty", "urandom",
    ];
    let mut found: Vec<String> = devices
        .split_whitespace()
        .filter(|name| !EVERY.contains(name) && *name != "zero" && format!("/dev/{name}") != DEVICE)
        .map(|name| format!("/dev/{name}"))
        .collect();
    // A line of /proc/self/mountinfo: id, parent, device, root, mount point, options, ...
    found.extend(mounts.lines().filter_map(|line| {
        let mut fields = line.split(' ').skip(4);
        let (point, options) = (fields.next()?, fields.next()?);
        (point.starts_with(DRIVER_FILES) && !options.split(',').any(|option| option == "ro"))
            .then(|| format!("{point} can be written to"))
    }));
    found
}

/// The bytes a scrub says it cleared: `cleared 8321499136 of 8388608000 on 1 GPU(s)`.
///
/// # Errors
/// What it printed instead, cut to a line.
pub fn cleared(printed: &str) -> Result<u64, String> {
    printed
        .lines()
        .find_map(|line| line.strip_prefix("cleared ")?.split(' ').next()?.parse().ok())
        .filter(|bytes| *bytes > 0)
        .ok_or_else(|| match printed.lines().rfind(|line| !line.trim().is_empty()) {
            Some(line) => line.trim().chars().take(200).collect(),
            None => "the scrub said nothing".to_owned(),
        })
}
