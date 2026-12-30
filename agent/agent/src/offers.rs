//! Deciding on an offer (ADR 0015): accept only work this host can do now.

use agent_proto::v1::OfferDeclineReason;

/// What the agent knows when an offer arrives.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[allow(clippy::struct_excessive_bools)] // Facts the decision reads, each its own condition, not mode flags.
pub struct OfferFacts {
    /// The offer's `expires_in` has already run out.
    pub expired: bool,
    /// Ctrl-C or a service stop is under way.
    pub shutting_down: bool,
    /// The agent has a session runner at all.
    pub can_run: bool,
    /// A self-test the owner or an admin asked for is running.
    pub self_test_running: bool,
    /// Sessions running now, and the most the control plane allows (`Welcome.policy`).
    pub running_sessions: i32,
    pub max_concurrent_sessions: i32,
    /// The owner is at the machine.
    pub owner_active: bool,
    /// Windows or the NVIDIA driver is missing security fixes (ADR 0092).
    pub out_of_date: bool,
    /// WSL is on mirrored networking, which the sandbox wasn't built for ([`crate::networking`]).
    pub mirrored_network: bool,
    /// One of the laptop's own checks fails ([`crate::checks`]).
    pub check_failed: bool,
    /// The hottest GPU's latest reading, if any reading has been taken.
    pub hottest_gpu_c: Option<i32>,
    /// The policy's temperature cap.
    pub gpu_temp_cap_c: i32,
    /// The largest GPU's memory, and what the offer needs.
    pub largest_gpu_vram_mb: i32,
    pub vram_needed_mb: i32,
    /// The most memory the host lets a job have, in MB, when the laptop's is known; and what the offer's container needs.
    pub memory_cap_mb: Option<i32>,
    pub memory_needed_mb: i32,
    /// The owner's emergency stop or maintenance holds now (ADR 0107).
    pub owner_stopped: bool,
    /// How long until the laptop must be free, when maintenance or a Windows restart is coming, and how long this
    /// job may run.
    pub free_in: Option<std::time::Duration>,
    pub max_runtime: Option<std::time::Duration>,
}

/// Accept, or the reason to decline, checked in this order.
///
/// # Errors
/// The first reason the offer can't be taken.
pub fn decide(facts: &OfferFacts) -> Result<(), OfferDeclineReason> {
    if facts.expired {
        return Err(OfferDeclineReason::Expired);
    }
    if facts.shutting_down {
        return Err(OfferDeclineReason::ShuttingDown);
    }
    if !facts.can_run {
        return Err(OfferDeclineReason::InsufficientResources);
    }
    if facts.self_test_running {
        return Err(OfferDeclineReason::SelfTestRunning);
    }
    if facts.out_of_date {
        return Err(OfferDeclineReason::OutOfDate);
    }
    if facts.mirrored_network {
        return Err(OfferDeclineReason::MirroredNetwork);
    }
    if facts.check_failed {
        return Err(OfferDeclineReason::CheckFailed);
    }
    if facts.running_sessions >= facts.max_concurrent_sessions {
        return Err(OfferDeclineReason::AtCapacity);
    }
    if facts.owner_active || facts.owner_stopped {
        return Err(OfferDeclineReason::OwnerActive);
    }
    // A job that might not be over by then isn't taken: better another laptop has it from the start.
    if facts.free_in.is_some_and(|free_in| facts.max_runtime.is_none_or(|longest| longest > free_in)) {
        return Err(OfferDeclineReason::ShuttingDown);
    }
    if facts.hottest_gpu_c.is_some_and(|temp| temp >= facts.gpu_temp_cap_c) {
        return Err(OfferDeclineReason::TooHot);
    }
    if facts.largest_gpu_vram_mb < facts.vram_needed_mb {
        return Err(OfferDeclineReason::InsufficientResources);
    }
    if facts.memory_cap_mb.is_some_and(|cap| facts.memory_needed_mb > cap) {
        return Err(OfferDeclineReason::InsufficientResources);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const FITS: OfferFacts = OfferFacts {
        expired: false,
        shutting_down: false,
        can_run: true,
        self_test_running: false,
        running_sessions: 0,
        max_concurrent_sessions: 1,
        owner_active: false,
        out_of_date: false,
        mirrored_network: false,
        check_failed: false,
        hottest_gpu_c: Some(60),
        gpu_temp_cap_c: 85,
        largest_gpu_vram_mb: 12_282,
        vram_needed_mb: 1024,
        memory_cap_mb: Some(8_192),
        memory_needed_mb: 2_048,
        owner_stopped: false,
        free_in: None,
        max_runtime: Some(std::time::Duration::from_secs(3600)),
    };

    #[test]
    fn an_offer_that_fits_is_accepted() {
        assert_eq!(decide(&FITS), Ok(()));
        assert_eq!(decide(&OfferFacts { hottest_gpu_c: None, ..FITS }), Ok(()), "no reading yet");
    }

    #[test]
    fn each_reason_declines() {
        let cases = [
            (OfferFacts { expired: true, ..FITS }, OfferDeclineReason::Expired),
            (OfferFacts { shutting_down: true, ..FITS }, OfferDeclineReason::ShuttingDown),
            (OfferFacts { can_run: false, ..FITS }, OfferDeclineReason::InsufficientResources),
            (OfferFacts { self_test_running: true, ..FITS }, OfferDeclineReason::SelfTestRunning),
            (OfferFacts { running_sessions: 1, ..FITS }, OfferDeclineReason::AtCapacity),
            (OfferFacts { owner_active: true, ..FITS }, OfferDeclineReason::OwnerActive),
            (OfferFacts { out_of_date: true, ..FITS }, OfferDeclineReason::OutOfDate),
            (OfferFacts { mirrored_network: true, ..FITS }, OfferDeclineReason::MirroredNetwork),
            (OfferFacts { check_failed: true, ..FITS }, OfferDeclineReason::CheckFailed),
            (OfferFacts { hottest_gpu_c: Some(85), ..FITS }, OfferDeclineReason::TooHot),
            (OfferFacts { vram_needed_mb: 16_384, ..FITS }, OfferDeclineReason::InsufficientResources),
            (OfferFacts { memory_needed_mb: 8_193, ..FITS }, OfferDeclineReason::InsufficientResources),
            (OfferFacts { owner_stopped: true, ..FITS }, OfferDeclineReason::OwnerActive),
            (
                OfferFacts { free_in: Some(std::time::Duration::from_secs(3599)), ..FITS },
                OfferDeclineReason::ShuttingDown,
            ),
        ];
        for (facts, reason) in cases {
            assert_eq!(decide(&facts), Err(reason), "{facts:?}");
        }
    }

    #[test]
    fn a_job_that_fits_the_hosts_memory_limit_is_taken_and_no_known_limit_means_no_limit() {
        assert_eq!(decide(&OfferFacts { memory_needed_mb: 8_192, ..FITS }), Ok(()), "exactly the cap");
        assert_eq!(decide(&OfferFacts { memory_cap_mb: None, memory_needed_mb: 1 << 20, ..FITS }), Ok(()));
    }

    #[test]
    fn an_expired_offer_is_declined_as_expired_whatever_else_is_true() {
        let everything_wrong = OfferFacts { expired: true, owner_active: true, shutting_down: true, ..FITS };
        assert_eq!(decide(&everything_wrong), Err(OfferDeclineReason::Expired));
    }
}
