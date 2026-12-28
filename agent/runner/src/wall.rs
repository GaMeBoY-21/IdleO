//! The second wall (ADR 0089): what this distribution's own services may send to. The sandbox's rules ([`crate::sandbox`])
//! keep a job off the home network; the slice every service of ours runs in (`agent/distro/idleo.slice`, built into the
//! runner) keeps the services themselves off it, by systemd's filter on what they send.
//!
//! It is checked before every job, as the network rules are, and by what it does as well as what it says: systemd holds
//! exactly the ranges of this runner's copy, containerd and the runner are inside, and a packet to each range is refused.
//! What was changed is undone once and checked again; a job starts only if it holds then.

use std::collections::BTreeSet;
use std::io::ErrorKind;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, ToSocketAddrs, UdpSocket};
use std::path::Path;

/// The slice's file, as the distribution carries it.
pub const SLICE: &str = include_str!("../../distro/idleo.slice");
/// The slice's name, for systemd.
pub const NAME: &str = "idleo.slice";
/// The services that must be inside it.
const INSIDE: [&str; 2] = ["containerd.service", "idleo-runner.service"];
/// Where this distribution's own names are looked up.
const RESOLV_CONF: &str = "/etc/resolv.conf";
/// A port nothing listens on (discard): a packet to it that gets out does nothing.
const NOWHERE: u16 = 9;

/// An address range, `10.0.0.0/8`.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub struct Range {
    address: IpAddr,
    bits: u8,
}

impl Range {
    fn parse(text: &str) -> Option<Self> {
        let (address, bits) = text.split_once('/').map_or((text, None), |(address, bits)| (address, Some(bits)));
        let address: IpAddr = address.parse().ok()?;
        let widest = if address.is_ipv4() { 32 } else { 128 };
        let bits = bits.map_or(Some(widest), |bits| bits.parse().ok())?;
        (bits <= widest).then_some(Self { address, bits })
    }

    fn one(address: Ipv4Addr) -> Self {
        Self { address: address.into(), bits: 32 }
    }

    fn holds(self, address: IpAddr) -> bool {
        let same = |ours: u128, theirs: u128, width: u32| {
            let drop = width - u32::from(self.bits);
            drop >= 128 || ours >> drop == theirs >> drop
        };
        match (self.address, address) {
            (IpAddr::V4(ours), IpAddr::V4(theirs)) => same(ours.to_bits().into(), theirs.to_bits().into(), 32),
            (IpAddr::V6(ours), IpAddr::V6(theirs)) => same(ours.to_bits(), theirs.to_bits(), 128),
            _ => false,
        }
    }

    /// An address inside, to try: not the network's own, which some stacks treat as a broadcast.
    fn sample(self) -> IpAddr {
        match self.address {
            IpAddr::V4(address) => Ipv4Addr::from_bits(address.to_bits() | 5).into(),
            IpAddr::V6(address) => std::net::Ipv6Addr::from_bits(address.to_bits() | 5).into(),
        }
    }
}

impl std::fmt::Display for Range {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}/{}", self.address, self.bits)
    }
}

/// What the slice denies and what it allows of that; what's allowed wins.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Wall {
    pub deny: BTreeSet<Range>,
    pub allow: BTreeSet<Range>,
}

impl Wall {
    /// Reads the two properties from a unit file's text or from what `systemctl show` prints, which write them alike.
    ///
    /// # Errors
    /// If a range isn't one.
    pub fn parse(text: &str) -> Result<Self, String> {
        let ranges = |name: &str| -> Result<BTreeSet<Range>, String> {
            text.lines()
                .filter_map(|line| line.trim().strip_prefix(name)?.strip_prefix('='))
                .flat_map(str::split_whitespace)
                .map(|range| Range::parse(range).ok_or_else(|| format!("{range} isn't an address range")))
                .collect()
        };
        Ok(Self { deny: ranges("IPAddressDeny")?, allow: ranges("IPAddressAllow")? })
    }

    /// The wall this runner's distribution must have: its file's, and in a development distribution also `development`, the
    /// addresses its marker sends it to.
    ///
    /// # Errors
    /// If the file built into this runner can't be read, which its test rules out.
    pub fn expected(development: &BTreeSet<Ipv4Addr>) -> Result<Self, String> {
        let mut wall = Self::parse(SLICE)?;
        wall.allow.extend(development.iter().copied().map(Range::one));
        Ok(wall)
    }

    fn refuses(&self, address: IpAddr) -> bool {
        self.deny.iter().any(|range| range.holds(address)) && !self.allow.iter().any(|range| range.holds(address))
    }

    /// Whether `held`, systemd's own, is this wall, in a line when it isn't.
    fn same_as(&self, held: &Self) -> Result<(), String> {
        let list = |ranges: &[Range]| ranges.iter().map(ToString::to_string).collect::<Vec<_>>().join(", ");
        let missing: Vec<Range> = self.deny.difference(&held.deny).copied().collect();
        let opened: Vec<Range> = held.allow.difference(&self.allow).copied().collect();
        if !missing.is_empty() {
            Err(format!("{NAME} doesn't keep this distribution off {}", list(&missing)))
        } else if !opened.is_empty() {
            Err(format!("{NAME} lets this distribution reach {}", list(&opened)))
        } else if self == held {
            Ok(())
        } else {
            Err(format!("{NAME} isn't this runner's"))
        }
    }

    /// Sends a packet to an address in each denied range: every one must be refused on the way out. A range there's no route to
    /// can't be reached either.
    fn holds(&self) -> Result<(), String> {
        for range in &self.deny {
            let target = range.sample();
            if self.refuses(target) && sent(target) {
                return Err(format!("a packet to {target} left this distribution, which {NAME} must refuse"));
            }
        }
        Ok(())
    }
}

/// Whether a packet to `address` gets out of this program's sockets.
fn sent(address: IpAddr) -> bool {
    let any: SocketAddr = if address.is_ipv4() { ([0, 0, 0, 0], 0).into() } else { ([0_u16; 8], 0).into() };
    UdpSocket::bind(any)
        .and_then(|socket| {
            socket.connect((address, NOWHERE))?;
            // Nothing listens there: an earlier packet's "port unreachable" would come back as an error of this send.
            match socket.send(b"\n") {
                Err(e) if e.kind() == ErrorKind::ConnectionRefused => Ok(1),
                other => other,
            }
        })
        .is_ok()
}

/// Every nameserver `resolv.conf` names.
fn nameservers(resolv_conf: &str) -> Vec<IpAddr> {
    resolv_conf
        .lines()
        .filter_map(|line| line.trim().strip_prefix("nameserver")?.split_whitespace().next()?.parse().ok())
        .collect()
}

/// Where a development distribution's marker sends it: its registry, the machine that is its `localhost`, and its own
/// nameservers. All of them are private addresses, which a release distribution never reaches.
fn development_addresses(marker: &str, resolv_conf: &str) -> BTreeSet<Ipv4Addr> {
    let named = marker.lines().filter_map(|line| {
        let name = line.strip_prefix("registry=").or_else(|| line.strip_prefix("localhost="))?.trim();
        Some(name.rsplit_once(':').map_or(name, |(host, _)| host))
    });
    let looked_up = named.filter_map(|name| (name, 0).to_socket_addrs().ok()).flatten().map(|found| found.ip());
    looked_up
        .chain(nameservers(resolv_conf))
        .filter_map(|address| match address {
            IpAddr::V4(address) => Some(address),
            IpAddr::V6(_) => None,
        })
        .collect()
}

/// Names are looked up at WSL's own DNS address, which the wall lets through. Where Windows has that turned off (or is
/// Windows 10), WSL names its gateway instead, which is Windows itself, or the home router: then this distribution asks the
/// public resolvers a job's questions go to, so that no hole is needed.
fn nameservers_outside(wall: &Wall, path: &Path) -> Result<(), String> {
    let text = std::fs::read_to_string(path).unwrap_or_default();
    let found = nameservers(&text);
    if !found.is_empty() && !found.iter().any(|address| wall.refuses(*address)) {
        return Ok(());
    }
    tracing::warn!("this distribution's nameserver is on the home network; asking the public ones instead");
    let [first, second] = crate::dns::RESOLVERS;
    let ours = format!("nameserver {first}\nnameserver {second}\n");
    // WSL's file is a link to one its distributions share: the link goes, and the others keep theirs.
    if path.is_symlink() {
        std::fs::remove_file(path).map_err(|e| format!("{} can't be replaced: {e}", path.display()))?;
    }
    std::fs::write(path, ours).map_err(|e| format!("{} can't be written: {e}", path.display()))
}

async fn systemctl(arguments: &[&str]) -> Result<String, String> {
    let done = tokio::time::timeout(
        std::time::Duration::from_secs(20),
        tokio::process::Command::new("systemctl").args(arguments).kill_on_drop(true).output(),
    )
    .await
    .map_err(|_| "systemctl took longer than 20 s".to_owned())?
    .map_err(|e| format!("systemctl couldn't be started: {e}"))?;
    if done.status.success() {
        Ok(String::from_utf8_lossy(&done.stdout).into_owned())
    } else {
        Err(format!("systemctl {} failed: {}", arguments[0], String::from_utf8_lossy(&done.stderr).trim()))
    }
}

/// What systemd holds, where the services are, and what a packet does.
async fn check(expected: &Wall) -> Result<(), String> {
    let held = Wall::parse(&systemctl(&["show", NAME, "--property=IPAddressDeny,IPAddressAllow"]).await?)?;
    expected.same_as(&held)?;
    for service in INSIDE {
        let group = systemctl(&["show", service, "--property=ControlGroup", "--value"]).await?;
        // Stopped, it has none; the runner needs containerd running for anything else it does.
        let group = group.trim();
        if !group.is_empty() && !group.starts_with(&format!("/{NAME}/")) {
            return Err(format!("{service} isn't inside {NAME}"));
        }
    }
    expected.holds()
}

/// Makes sure the wall is this runner's and holds, undoing once what was changed.
///
/// # Errors
/// What still isn't right, in words for the host's self-test and the session's log.
pub async fn ready(development_marker: Option<&str>) -> Result<(), String> {
    let resolv_conf = std::fs::read_to_string(RESOLV_CONF).unwrap_or_default();
    let development = development_marker.map(|marker| development_addresses(marker, &resolv_conf)).unwrap_or_default();
    let expected = Wall::expected(&development)?;
    nameservers_outside(&expected, Path::new(RESOLV_CONF))?;
    let Err(first) = check(&expected).await else { return Ok(()) };
    tracing::warn!(%first, "the wall round this distribution isn't this runner's; raising it again");
    systemctl(&["revert", NAME]).await?;
    if !development.is_empty() {
        let allow = development.iter().map(ToString::to_string).collect::<Vec<_>>().join(" ");
        systemctl(&["set-property", "--runtime", NAME, &format!("IPAddressAllow={allow}")]).await?;
    }
    check(&expected).await.map_err(|second| format!("{first}; after raising it again: {second}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wall() -> Wall {
        Wall::expected(&BTreeSet::new()).unwrap()
    }

    #[test]
    fn it_refuses_every_range_a_job_is_refused_and_all_ipv6() {
        let wall = wall();
        let blocked = crate::sandbox::RULES.split("set blocked_v4 {").nth(1).unwrap().split("}\n").next().unwrap();
        let ranges: Vec<Range> = blocked.split([',', '{', '\n']).filter_map(|part| Range::parse(part.trim())).collect();
        assert_eq!(ranges.len(), 14, "the sandbox's own list, read whole");
        for range in ranges {
            assert!(wall.deny.contains(&range), "{range} is refused to a job and not to what starts it");
        }
        for address in ["192.168.1.1", "10.0.0.1", "172.17.0.1", "169.254.169.254", "127.0.0.1", "::1", "2001:db8::1"] {
            assert!(wall.refuses(address.parse().unwrap()), "{address}");
        }
    }

    #[test]
    fn it_lets_through_the_internet_wsls_own_dns_and_the_session_networks_and_nothing_else() {
        let wall = wall();
        assert_eq!(
            wall.allow.iter().map(ToString::to_string).collect::<Vec<_>>(),
            ["10.255.255.254/32", "172.30.0.0/19"]
        );
        let last = crate::nerdctl::SLOTS - 1;
        for address in ["1.1.1.1", "10.255.255.254", "172.30.0.1", &format!("172.30.{last}.1")] {
            assert!(!wall.refuses(address.parse().unwrap()), "{address}");
        }
        assert!(wall.refuses(format!("172.30.{}.1", last + 1).parse().unwrap()), "only the networks there are");
    }

    #[test]
    fn a_wall_somebody_changed_is_found_and_told() {
        let wall = wall();
        // What systemctl prints: its own order.
        let shown = "IPAddressAllow=172.30.0.0/19 10.255.255.254/32\nIPAddressDeny=";
        let deny: Vec<String> = wall.deny.iter().rev().map(ToString::to_string).collect();
        assert_eq!(wall.same_as(&Wall::parse(&format!("{shown}{}\n", deny.join(" "))).unwrap()), Ok(()));
        let gone = Wall::parse(&format!("{shown}{}", deny.join(" ").replace("192.168.0.0/16", ""))).unwrap();
        assert!(wall.same_as(&gone).unwrap_err().contains("doesn't keep this distribution off 192.168.0.0/16"));
        let opened =
            format!("IPAddressAllow=192.168.1.0/24 {shown}{}", deny.join(" ")).replacen(" IPAddressAllow=", " ", 1);
        assert!(wall.same_as(&Wall::parse(&opened).unwrap()).unwrap_err().contains("reach 192.168.1.0/24"));
        assert!(wall.same_as(&Wall::default()).is_err(), "no wall at all");
    }

    #[test]
    fn a_nameserver_on_the_home_network_is_replaced_and_wsls_own_is_kept() {
        let folder = tempfile::tempdir().unwrap();
        let (shared, link) = (folder.path().join("shared"), folder.path().join("resolv.conf"));
        for (nameserver, kept) in [("10.255.255.254", true), ("172.22.16.1", false), ("fe80::1", false)] {
            let text = format!("# WSL's\nnameserver {nameserver}\n");
            std::fs::write(&shared, &text).unwrap();
            let _ = std::fs::remove_file(&link);
            std::os::unix::fs::symlink(&shared, &link).unwrap();
            nameservers_outside(&wall(), &link).unwrap();
            let expected = if kept { text.clone() } else { "nameserver 1.1.1.1\nnameserver 8.8.8.8\n".to_owned() };
            assert_eq!(std::fs::read_to_string(&link).unwrap(), expected);
            assert_eq!(std::fs::read_to_string(&shared).unwrap(), text, "the other distributions keep theirs");
        }
    }

    #[test]
    fn only_a_development_distribution_reaches_where_its_marker_sends_it() {
        let named = development_addresses("registry=192.168.1.7:5000\nabuse-name=x\n", "nameserver 192.168.65.7\n");
        assert_eq!(named, BTreeSet::from([Ipv4Addr::new(192, 168, 1, 7), Ipv4Addr::new(192, 168, 65, 7)]));
        let wall = Wall::expected(&named).unwrap();
        assert!(!wall.refuses("192.168.1.7".parse().unwrap()) && wall.refuses("192.168.1.8".parse().unwrap()));
    }
}
