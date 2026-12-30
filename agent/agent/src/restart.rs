//! A Windows restart that is waiting (ADR 0107). Windows restarts for an update by itself outside the owner's active hours,
//! so while one waits, the only job taken is one that is over before those hours end.

use std::time::Duration;

use time::OffsetDateTime;

/// How long until Windows may restart: `None` when none waits. `active` is the hours of the day, local time, in which
/// Windows doesn't restart by itself, from and until; `local` is the time here.
#[must_use]
pub fn free_for(pending: bool, active: (u8, u8), local: OffsetDateTime) -> Option<Duration> {
    if !pending {
        return None;
    }
    let (from, until) = (u32::from(active.0 % 24), u32::from(active.1 % 24));
    let now = u32::from(local.hour()) * 3_600 + u32::from(local.minute()) * 60 + u32::from(local.second());
    let day = 24 * 3_600;
    // Measured from the start of the active hours, so hours that pass midnight need no case of their own.
    let into = (now + day - from * 3_600) % day;
    let length = (until * 3_600 + day - from * 3_600) % day;
    Some(Duration::from_secs(u64::from(length.saturating_sub(into))))
}

/// Looks every few minutes and tells the host.
#[cfg(windows)]
pub async fn watch(host: std::sync::Arc<crate::host::Host>) {
    /// Windows' own active hours until the owner changes them.
    const USUAL: (u8, u8) = (8, 17);
    let mut ticks = tokio::time::interval(Duration::from_secs(5 * 60));
    loop {
        ticks.tick().await;
        let offset = time::UtcOffset::current_local_offset().unwrap_or(time::UtcOffset::UTC);
        let active = agent_windows::active_hours().unwrap_or(USUAL);
        host.set_restart(free_for(
            agent_windows::restart_pending(),
            active,
            OffsetDateTime::now_utc().to_offset(offset),
        ));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(hour: u8) -> OffsetDateTime {
        OffsetDateTime::UNIX_EPOCH.replace_hour(hour).expect("an hour of the day")
    }

    #[test]
    fn a_job_gets_only_what_is_left_of_the_active_hours() {
        let hours = |h: u64| Some(Duration::from_secs(h * 3_600));
        assert_eq!(free_for(false, (8, 17), at(12)), None);
        assert_eq!(free_for(true, (8, 17), at(12)), hours(5));
        assert_eq!(free_for(true, (8, 17), at(19)), hours(0), "outside them, any moment");
        assert_eq!(free_for(true, (18, 9), at(23)), hours(10), "hours past midnight");
        assert_eq!(free_for(true, (18, 9), at(9)), hours(0));
    }
}
