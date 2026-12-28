# 0089. A second wall, round the Linux distribution itself

- **Status:** Accepted
- **Date:** 2026-12-28

Sources:
- ADRs 0033, 0035, 0081; `agent/distro/sandbox.nft`
- WSL's kernel configuration, branch linux-msft-wsl-6.18.y (`CONFIG_CGROUP_BPF=y`, `CONFIG_BPF_SYSCALL=y`, `# CONFIG_NFT_SOCKET is not set`): https://github.com/microsoft/WSL2-Linux-Kernel
- WSL's DNS tunnelling address, `LX_INIT_DNS_TUNNELING_IP_ADDRESS` in `src/linux/init/lxinitshared.h`: https://github.com/microsoft/WSL
- WSL's networking modes: https://learn.microsoft.com/windows/wsl/networking
- systemd's `IPAddressAllow=` and `IPAddressDeny=`, systemd.resource-control(5)

## Context

`sandbox.nft` keeps a job off the owner's home network: the router, the printers, the other computers, and Windows itself (ADR 0035). It filters what the jobs' bridges send. What our own services in the distribution send was not filtered at all. containerd, which unpacks images strangers built, and the runner, which reads folders strangers wrote, run as root there and could open a connection to `192.168.1.1`. A hole in either would have put the home network in front of whoever found it.

An output rule in the same nftables table is the obvious second wall, and it's wrong on a laptop, for two reasons:
- **Every WSL distribution of a laptop shares one network.** A rule on what "this machine" sends would also cut the owner's Ubuntu off their own router, NAS and printer. We never change what the owner's other software can do.
- **WSL's kernel can't tell our services apart in nftables.** The match for "from this cgroup" is `CONFIG_NFT_SOCKET`, which is off in it.

## Decision

1. **Everything IdleO runs in the distribution is in one systemd slice, `idleo.slice`**: the runner, containerd, and the two services that load the rules and import the images. The slice has systemd's address filter: a program in the kernel on the slice's cgroup, which sees every packet its services send. It's per slice, so the owner's other distributions aren't touched.
2. **It refuses the ranges `sandbox.nft` blocks, and all IPv6.** That's private, link-local, metadata, carrier-grade, loopback, multicast and reserved addresses. A unit test holds the two lists together. Loopback is among them because in WSL's mirrored networking `127.0.0.1` reaches Windows' own services.
3. **Except two things.** WSL's own DNS address, `10.255.255.254`, which is always this machine's; and the session networks, `172.30.0.0/19`, where the runner's forwarder answers jobs' DNS questions. On a laptop where WSL points names at the home router instead (no DNS tunnelling), the runner looks names up through 1.1.1.1 and 8.8.8.8 rather than opening the router's address.
4. **It's checked before every start, like the session rules** (`agent/runner/src/wall.rs`), by what it says and by what it does:
   - systemd holds exactly the ranges built into this runner;
   - containerd and the runner are inside the slice;
   - a packet to an address in each refused range is refused.

   Anything different is put back once and checked again. If it still differs, no job starts (`sandbox_not_ready`). The self-test's `sandbox_rules` includes it.
5. **A development distribution** also lets through what its marker names, the Mac's registry and storage. A release has no marker.

### What it doesn't stop

- **Root inside the distribution can take it down**, as it can the session rules. The checks notice before the next job, not during this one.
- **What runs outside the slice isn't filtered by it.** A job's container has its own cgroup and its own rules (`sandbox.nft`); a process that got out of its container and moved itself out of our slice has neither.
- **Public addresses go through**, because images, storage and our server have them. A home network that numbers its devices with public IPv4 addresses isn't protected by this.
- **So it isn't the wall that holds after an escape.** That has to be Windows' own, which nothing in Linux can undo: a firewall round WSL's virtual machine, or a machine of our own. It's being measured on a real laptop before any choice.

What only a real laptop can show, and nothing here claims: that the filter loads on WSL's own kernel in both networking modes, which DNS address each mode gives, and what Windows 10 (no DNS tunnelling) does.

## Alternatives considered

- **An nftables output rule for the whole network namespace.** It cuts off the owner's other Linux apps.
- **An nftables rule by user id.** containerd and the runner are root, and so is much of the owner's own distribution.
- **A network namespace of our own for the services.** It would need its own route, address translation and DNS inside a network we don't own, and a mirrored-mode laptop behaves differently. It's more to break for the same wall.
- **A policy by content only.** An earlier fault was a rule that read right and did nothing, so the check also sends a packet.

## Consequences

- A hole in containerd, or in how the runner reads a job's folders, no longer opens the home network by itself.
- Anything new our services must reach at a private address needs a line here and a test. There's none today.
- `agent/runner/tests/hostile/run.sh` has a test beside its 29 rows, printed as `WALL-CHECK`: with the wall up, our services reach the internet and no blocked range; with it opened by hand, the next job's check puts it back.
