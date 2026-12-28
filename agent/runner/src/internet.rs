//! The internet a session may reach (ADR 0081): allowed by name, enforced by address.
//!
//! A session has a list of site names ([`Sites`]). Its DNS forwarder ([`crate::dns`]) answers for nothing else, and before the
//! job gets an answer, the addresses in it go into the sandbox's set of addresses that session's network may open a
//! connection to ([`Door`]), each for as long as the answer is good for. So a bare address the job never looked up, and
//! another resolver over HTTPS, are met by the rules' last line, as everything else is.
//!
//! What this can't tell apart: two sites behind one address. A CDN serves thousands, and a job that has looked up an allowed one
//! can ask the same address for another by name.

use std::collections::HashMap;
use std::fmt::Write as _;
use std::net::Ipv4Addr;
use std::time::{Duration, Instant};

use serde_json::Value;

use crate::machine::Fut;
use crate::sandbox::BRIDGE_PREFIX;

/// The sites every job may reach unless its renter chose otherwise: what a start from an agent that names none gets.
const DEFAULT_SITES: &str = include_str!("../../../api/internet-sites.json");
/// The set of [`crate::sandbox::RULES`] that holds, for each session's network, the addresses it may connect to.
pub const SET: &str = "session_web_v4";
/// How long an address stays at least: long enough for a program that looked it up to use it.
const SHORTEST: Duration = Duration::from_mins(1);
/// And at most, whatever the record says. The answer the job gets says no more than this either, so a program that keeps answers
/// asks again in time.
pub const LONGEST: Duration = Duration::from_hours(1);
/// The most addresses one session may have open at once, so a name that answers with ever new ones can't fill the set.
const MOST_ADDRESSES: usize = 2_048;

/// The names one session may look up.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Sites(Vec<String>);

impl Sites {
    /// The names a start gives. None at all means an agent from before there were any: the default list, never everything.
    #[must_use]
    pub fn of(names: Option<&[String]>) -> Self {
        match names {
            Some(names) => Self(names.iter().map(|name| name.to_ascii_lowercase()).collect()),
            None => Self::packages(),
        }
    }

    /// The default list.
    fn packages() -> Self {
        let file: Value = serde_json::from_str(DEFAULT_SITES).unwrap_or_default();
        let groups = file.get("groups").and_then(Value::as_array).into_iter().flatten();
        let sites = groups.flat_map(|group| group.get("sites").and_then(Value::as_array).into_iter().flatten());
        Self(sites.filter_map(|site| site.get("name")?.as_str().map(str::to_owned)).collect())
    }

    /// Whether `name`, lower-case with no trailing dot, is on the list. `*.example.org` is any one label before
    /// `example.org`: not `example.org` itself, and nothing deeper.
    #[must_use]
    pub fn allow(&self, name: &str) -> bool {
        let above = name.split_once('.').map(|(_, above)| above);
        self.0.iter().any(|site| match site.strip_prefix("*.") {
            Some(suffix) => above == Some(suffix),
            None => site == name,
        })
    }
}

/// Addresses, each with how long it's good for.
pub type Timed = Vec<(Ipv4Addr, Duration)>;

/// Where the addresses of an answer go before the job has it.
pub trait Opener: Send + Sync {
    /// Lets the session connect to each address for at least the time beside it.
    fn open(&self, addresses: Timed) -> Fut<'_, Result<(), String>>;
}

/// One session's addresses, in the sandbox's rules.
pub struct Door {
    slot: u8,
    /// Until when each is open: two names can share an address, and the later end counts.
    until: tokio::sync::Mutex<HashMap<Ipv4Addr, Instant>>,
}

impl Door {
    /// The door of the session on network `slot`.
    #[must_use]
    pub fn new(slot: u8) -> Self {
        Self { slot, until: tokio::sync::Mutex::default() }
    }
}

impl Opener for Door {
    fn open(&self, addresses: Timed) -> Fut<'_, Result<(), String>> {
        Box::pin(async move {
            // Held through `nft`, so two answers can't cross and leave the shorter time.
            let mut until = self.until.lock().await;
            let now = Instant::now();
            until.retain(|_, end| *end > now);
            let mut open = Vec::new();
            for (address, good_for) in addresses {
                let end = now + good_for.clamp(SHORTEST, LONGEST);
                let end = until.get(&address).map_or(end, |had| end.max(*had));
                if !until.contains_key(&address) && until.len() >= MOST_ADDRESSES {
                    return Err(format!("the session has {MOST_ADDRESSES} addresses open already"));
                }
                until.insert(address, end);
                open.push((address, end - now));
            }
            crate::nerdctl::nft(&open_script(self.slot, &open), "letting a session reach a site").await
        })
    }
}

/// The `nft` script that opens `addresses` to the session on network `slot`, in one transaction. An address that's there
/// already is taken out and put back, which is the one way to give it a new end.
#[must_use]
pub fn open_script(slot: u8, addresses: &[(Ipv4Addr, Duration)]) -> String {
    let mut script = String::new();
    for (address, good_for) in addresses {
        let member = format!("\"{BRIDGE_PREFIX}{slot}\" . {address}");
        let timed = format!("{member} timeout {}s", good_for.as_secs().max(1));
        let _ = writeln!(script, "add element inet idleo {SET} {{ {timed} }}");
        let _ = writeln!(script, "delete element inet idleo {SET} {{ {member} }}");
        let _ = writeln!(script, "add element inet idleo {SET} {{ {timed} }}");
    }
    script
}

/// Each address `nft -j list set inet idleo session_web_v4` shows open, with the bridge it's open to.
fn open_pairs(listing: &str) -> Vec<(String, String)> {
    let parsed: Value = serde_json::from_str(listing).unwrap_or_default();
    let sets =
        parsed.get("nftables").and_then(Value::as_array).into_iter().flatten().filter_map(|item| item.get("set"));
    let members = sets.flat_map(|set| set.get("elem").and_then(Value::as_array).into_iter().flatten());
    members
        .filter_map(|member| {
            let pair = member.pointer("/elem/val/concat").or_else(|| member.get("concat")).and_then(Value::as_array)?;
            let [of, address] = pair.as_slice() else { return None };
            Some((of.as_str()?.to_owned(), address.as_str()?.to_owned()))
        })
        .collect()
}

/// The script that closes every address `nft -j list set inet idleo session_web_v4` shows open to the session on network
/// `slot`; empty when there are none.
#[must_use]
pub fn close_script(listing: &str, slot: u8) -> String {
    let bridge = format!("{BRIDGE_PREFIX}{slot}");
    let mut script = String::new();
    for (of, address) in open_pairs(listing) {
        if of == bridge {
            let _ = writeln!(script, "delete element inet idleo {SET} {{ \"{bridge}\" . {address} }}");
        }
    }
    script
}

/// The network of each address that listing shows open, one entry for each address.
#[must_use]
pub fn open_slots(listing: &str) -> Vec<u8> {
    open_pairs(listing).iter().filter_map(|(of, _)| of.strip_prefix(BRIDGE_PREFIX)?.parse().ok()).collect()
}

/// The IPv4 addresses in a DNS answer, each with its record's time, and the answer with no record's time above [`LONGEST`].
/// `None` for a message that can't be read whole: the job isn't given what couldn't be checked.
#[must_use]
pub fn addresses(mut answer: Vec<u8>) -> Option<(Timed, Vec<u8>)> {
    let number =
        |bytes: &[u8], at: usize| Some(usize::from(u16::from_be_bytes([*bytes.get(at)?, *bytes.get(at + 1)?])));
    let (questions, records) = (number(&answer, 4)?, number(&answer, 6)?);
    let mut at = 12;
    for _ in 0..questions {
        at = after_name(&answer, at)? + 4;
    }
    let mut found = Vec::new();
    for _ in 0..records {
        at = after_name(&answer, at)?;
        let (kind, class, length) = (number(&answer, at)?, number(&answer, at + 2)?, number(&answer, at + 8)?);
        let time: [u8; 4] = answer.get(at + 4..at + 8)?.try_into().ok()?;
        let time = Duration::from_secs(u32::from_be_bytes(time).into()).min(LONGEST);
        answer[at + 4..at + 8].copy_from_slice(&u32::try_from(time.as_secs()).ok()?.to_be_bytes());
        let data = answer.get(at + 10..at + 10 + length)?;
        if (kind, class) == (1, 1) {
            found.push((Ipv4Addr::from(<[u8; 4]>::try_from(data).ok()?), time));
        }
        at += 10 + length;
    }
    Some((found, answer))
}

/// Where the name at `at` ends: after its last label, or after the pointer it ends with.
fn after_name(message: &[u8], mut at: usize) -> Option<usize> {
    loop {
        match usize::from(*message.get(at)?) {
            0 => return Some(at + 1),
            length if length >= 0xC0 => return Some(at + 2),
            length => at += 1 + length,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sites(names: &[&str]) -> Sites {
        Sites::of(Some(&names.iter().map(|name| (*name).to_owned()).collect::<Vec<_>>()))
    }

    #[test]
    fn a_name_is_allowed_exactly_and_a_wildcard_is_one_level() {
        let sites = sites(&["pypi.org", "*.Hf.co"]);
        for allowed in ["pypi.org", "cdn-lfs-us-1.hf.co"] {
            assert!(sites.allow(allowed), "{allowed}");
        }
        for refused in
            ["www.pypi.org", "pypi.org.evil.example", "evilpypi.org", "org", "hf.co", "a.b.hf.co", "xhf.co", ""]
        {
            assert!(!sites.allow(refused), "{refused}");
        }
        assert!(!Sites::of(Some(&[])).allow("pypi.org"), "no internet is no site at all");
        let default = Sites::of(None);
        assert!(default.allow("files.pythonhosted.org") && default.allow("us.aws.cdn.hf.co"));
        assert!(!default.allow("example.com"), "an older agent's job gets the default list, never everything");
    }

    #[test]
    fn an_address_is_opened_for_one_network_and_closed_with_it() {
        let script = open_script(3, &[(Ipv4Addr::new(151, 101, 0, 223), Duration::from_mins(1))]);
        assert_eq!(
            script,
            "add element inet idleo session_web_v4 { \"idl3\" . 151.101.0.223 timeout 60s }\n\
             delete element inet idleo session_web_v4 { \"idl3\" . 151.101.0.223 }\n\
             add element inet idleo session_web_v4 { \"idl3\" . 151.101.0.223 timeout 60s }\n"
        );
        let listing = r#"{"nftables": [{"metainfo": {}}, {"set": {"name": "session_web_v4", "elem": [
            {"elem": {"val": {"concat": ["idl3", "151.101.0.223"]}, "timeout": 60, "expires": 41}},
            {"elem": {"val": {"concat": ["idl30", "151.101.0.223"]}, "timeout": 60, "expires": 41}}]}}]}"#;
        assert_eq!(open_slots(listing), [3, 30], "whose they are");
        assert_eq!(close_script(listing, 3), "delete element inet idleo session_web_v4 { \"idl3\" . 151.101.0.223 }\n");
        assert_eq!(close_script(listing, 4), "");
        assert_eq!(close_script("", 3), "");
    }

    /// An answer for `a.b`: an alias, then two addresses, one good for a day and one for five seconds.
    fn answer() -> Vec<u8> {
        let mut message = vec![0xBE, 0xEF, 0x81, 0x80, 0, 1, 0, 3, 0, 0, 0, 0, 1, b'a', 1, b'b', 0, 0, 1, 0, 1];
        message.extend_from_slice(&[0xC0, 12, 0, 5, 0, 1, 0, 0, 0, 60, 0, 4, 1, b'c', 0xC0, 14]);
        message.extend_from_slice(&[0xC0, 33, 0, 1, 0, 1, 0, 1, 0x51, 0x80, 0, 4, 151, 101, 0, 223]);
        message.extend_from_slice(&[0xC0, 33, 0, 1, 0, 1, 0, 0, 0, 5, 0, 4, 151, 101, 64, 223]);
        message
    }

    #[test]
    fn the_addresses_of_an_answer_are_read_and_no_time_is_longer_than_an_hour() {
        let (found, told) = addresses(answer()).unwrap();
        assert_eq!(
            found,
            [(Ipv4Addr::new(151, 101, 0, 223), LONGEST), (Ipv4Addr::new(151, 101, 64, 223), Duration::from_secs(5))]
        );
        let (again, _) = addresses(told.clone()).unwrap();
        assert_eq!((again, told.len()), (found, answer().len()), "only the times changed");
        assert_eq!(addresses(answer()[..60].to_vec()), None, "cut short");
        assert_eq!(addresses(vec![0; 5]), None);
    }
}
