//! What a host is told when WSL is on mirrored networking (`.wslconfig`), which the sandbox wasn't built for: by setup before it
//! installs anything, and by the IdleO window when it's turned on afterwards, in the same words.

/// The big words.
pub const TITLE: &str = "WSL shares Windows' network";

/// What it is and the one fix.
pub const FIX: &str = "WSL is set to mirrored networking, which IdleO's Linux space wasn't built for. Remove networkingMode=mirrored from .wslconfig in your user folder, restart, and we'll carry on by ourselves.";
