# The oldest Windows and NVIDIA drivers a laptop may host on

A laptop runs strangers' code, so it hosts only on a Windows and an NVIDIA driver with their security fixes (ADR 0092). The
minimums are one file, [agent/distro/host-minimums.json](../../agent/distro/host-minimums.json), each entry with the vendor's
advisory. Setup, the self-test (`windows_current`, `gpu_driver_current`) and the running agent all read it. A laptop below it
gets no new jobs, is told so in one sentence with one button (**Open Windows Update** or **Get the driver**), and finishes the
job it has.

## When to look

Every month, after the second Tuesday (Windows) and whenever NVIDIA posts a GPU display driver bulletin. The
`HostMinimumsStale` alert says when nobody has for 45 days.

| Vendor | Page | Take from it |
| --- | --- | --- |
| Microsoft | https://msrc.microsoft.com/update-guide, products Windows 10 and 11, and the release's own KB page | the **Fixed build** of each release for a flaw that lets a guest, WSL, Hyper-V or the virtual GPU reach Windows, or raises a user to administrator |
| Microsoft | https://learn.microsoft.com/windows/release-health/windows11-release-information | a release that is new, and the day each stops getting security updates |
| NVIDIA | https://www.nvidia.com/en-us/security/ | the Windows table of the newest **GPU Display Driver** bulletin: the updated version of each branch, for GeForce and for RTX workstation cards |

Only the vendor's own pages count: a blog's build number is never copied in.

## Changing it

1. Edit `agent/distro/host-minimums.json`: the build **with its revision** (`26200.10248`), or the driver's version in its
   branch. Name the advisory. A release that stopped getting updates gets its end date; it can't host from the day after.
2. Set `version` to today. A list is only ever taken if it's newer.
3. `cargo test -p release minimums` from `agent/`: the file has to parse, and each branch's minimum still has to run the job
   image's CUDA.
4. Commit and push. Every app built from now on carries it.
5. Publish it to the laptops already out there: `IDLEO_RELEASE_KEY=<the key> scripts/go-online/host-minimums.sh` (production;
   it finds the feed's bucket and key itself), or `scripts/release/host-minimums.sh --dev` for the local stack.

The control plane reads it within `hosts.releases.refresh-every`, checks its signature and sends it to every connected agent
that holds an older one; each looks at its laptop at once, and setup asks for the same versions.

**Before raising a minimum the same week the fix came out**, think of the hosts: every laptop below it stops earning until its
owner updates. Windows' monthly release reaches most laptops within a week. For a flaw being used to break out of a guest, publish
at once.

## A mistake in it

A published list can only raise the app's own copy, never lower it, so a wrong list costs jobs, not safety. To undo one, publish
a corrected file with a newer version: the laptop takes the newer list and holds itself to the higher of that and its app's own.

## A host asks

- **"Update Windows", and Windows Update says it's up to date:** Settings, System, About gives the version and OS build. A
  Windows release past its end date gets no more updates: Windows Update offers the next release as a feature update, or the
  laptop can't host. Windows 10 needs Microsoft's Extended Security Updates.
- **"Update your NVIDIA driver", with a new number:** a higher number in another branch isn't newer: each branch has its own
  fix. NVIDIA's app installs the current one. A laptop maker's own driver may be months behind; NVIDIA's works.
