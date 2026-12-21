//! Whether this machine's clock is badly wrong (ADR 0061). Secure connections check certificates against the local clock, and
//! the control plane's certificates for this machine last hours, so a clock that is days out stops setup and the agent from
//! connecting at all, with an error that names a certificate and not the clock. Two signs, one rule each:
//!
//! - [`off_by`]: a server answered, and its `Date` is more than [`TOLERANCE`] from ours.
//! - [`in_error`]: a connection failed because a certificate was "expired" or "not valid yet" by our clock. With a clock
//!   that is right, that never happens with IdleO's certificates, which renew themselves long before they end.
//!
//! Nothing here sets the clock or uses the server's time for anything else: every "now" that counts is the control plane's.

use std::time::Duration;

use time::OffsetDateTime;

/// How far our clock may be from a server's before setup says it's wrong: a few minutes is normal drift and a slow
/// answer; certificates and short-lived tokens start to fail beyond it.
pub const TOLERANCE: Duration = Duration::from_mins(5);

/// How far `local` is from `server`, when that's more than [`TOLERANCE`].
#[must_use]
pub fn off_by(local: OffsetDateTime, server: OffsetDateTime) -> Option<Duration> {
    let apart = (local - server).unsigned_abs();
    (apart > TOLERANCE).then_some(apart)
}

/// Whether a connection's error says a certificate was out of date by our clock.
#[must_use]
pub fn in_error(error: &str) -> bool {
    let error = error.to_lowercase();
    // rustls's own words ("Expired", "NotValidYet", "certificate expired: verification time …"), and Windows' when its
    // verifier answers (CERT_E_EXPIRED, "the certificate … is not within its validity period").
    ["expired", "notvalidyet", "not valid yet", "validity period", "0x800b0101"].iter().any(|sign| error.contains(sign))
}

/// A server's `Date` header (RFC 7231's `Sun, 06 Nov 1994 08:49:37 GMT`), if it is one.
#[must_use]
pub fn parse_http_date(value: &str) -> Option<OffsetDateTime> {
    let format = time::macros::format_description!(
        "[weekday repr:short], [day] [month repr:short] [year] [hour]:[minute]:[second] GMT"
    );
    time::PrimitiveDateTime::parse(value.trim(), &format).ok().map(time::PrimitiveDateTime::assume_utc)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_few_minutes_is_drift_and_more_is_a_wrong_clock() {
        let server = OffsetDateTime::from_unix_timestamp(1_800_000_000).unwrap();
        assert_eq!(off_by(server + Duration::from_mins(4), server), None);
        assert_eq!(off_by(server - Duration::from_mins(4), server), None);
        assert_eq!(off_by(server + Duration::from_mins(6), server), Some(Duration::from_mins(6)));
        assert_eq!(
            off_by(server - Duration::from_hours(48), server),
            Some(Duration::from_hours(48)),
            "behind counts too"
        );
    }

    #[test]
    fn a_certificate_out_of_date_by_our_clock_is_a_wrong_clock_and_other_failures_are_not() {
        for clock in [
            "error sending request: invalid peer certificate: Expired",
            "invalid peer certificate: NotValidYet",
            "certificate expired: verification time 1800000000 (UNIX), but certificate is not valid after 1700000000",
            "A required certificate is not within its validity period (0x800B0101)",
        ] {
            assert!(in_error(clock), "{clock}");
        }
        for other in [
            "error sending request: connection refused",
            "invalid peer certificate: UnknownIssuer",
            "dns error: no such host",
            "operation timed out",
        ] {
            assert!(!in_error(other), "{other}");
        }
    }

    #[test]
    fn a_servers_date_is_read() {
        assert_eq!(
            parse_http_date("Mon, 21 Dec 2026 10:15:00 GMT"),
            Some(time::macros::datetime!(2026-12-21 10:15:00 UTC))
        );
        assert_eq!(parse_http_date("yesterday"), None);
    }
}
