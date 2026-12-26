//! Which NVIDIA cards may host, read from `api/gpu-classes.json`: the one copy of the rule, which the control plane reads
//! too (ADR 0085).
//!
//! A card counts if its CUDA compute capability is 7.5 (Turing: the RTX 20 and GTX 16 series) or higher and it has the
//! smallest GPU class's memory. Both are what the driver says, never read from the card's name. Memory is counted in
//! thousands of MB, as the control plane counts it, so a card sold as 4 GB that reports 4,094 MB is one.

use std::sync::LazyLock;

use serde::Deserialize;

/// The committed rule, one copy for everything that reads it.
const RULE: &str = include_str!("../../../api/gpu-classes.json");

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Rule {
    minimum_compute_capability: String,
    mb_per_gb: i32,
    classes_gb: Vec<i32>,
}

struct Least {
    capability: (u32, u32),
    memory_gb: i32,
    vram_mb: i32,
}

static LEAST: LazyLock<Least> = LazyLock::new(|| {
    let rule: Rule = serde_json::from_str(RULE).expect("api/gpu-classes.json is the committed rule");
    let memory_gb = rule.classes_gb.into_iter().min().expect("api/gpu-classes.json names a class");
    Least {
        capability: parse(&rule.minimum_compute_capability).expect("api/gpu-classes.json's capability is a version"),
        memory_gb,
        vram_mb: memory_gb * rule.mb_per_gb,
    }
});

/// Whether a card may host, and if not, why.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Standing {
    /// It may host.
    Counts,
    /// Its driver doesn't say what it can run, so it's refused, never guessed at.
    Unreadable,
    /// Older than Turing: the CUDA and `PyTorch` builds renters use dropped it.
    TooOld,
    /// New enough, with too little memory.
    TooSmall,
}

/// Where a card with `vram_mb` of memory and `compute_capability` ("8.9"; empty when the driver wouldn't say) stands.
#[must_use]
pub fn standing(vram_mb: i32, compute_capability: &str) -> Standing {
    match parse(compute_capability) {
        None | Some((0, _)) => Standing::Unreadable,
        Some(capability) if capability < LEAST.capability => Standing::TooOld,
        Some(_) if vram_mb < LEAST.vram_mb => Standing::TooSmall,
        Some(_) => Standing::Counts,
    }
}

/// The least memory a card may have, in GB, for the words a person reads.
#[must_use]
pub fn least_memory_gb() -> i32 {
    LEAST.memory_gb
}

fn parse(capability: &str) -> Option<(u32, u32)> {
    let (major, minor) = capability.trim().split_once('.')?;
    Some((major.parse().ok()?, minor.parse().ok()?))
}
