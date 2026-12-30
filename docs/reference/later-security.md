# What later security needs (on paper)

Nothing here is built. It says what NVIDIA and Microsoft offer a laptop today, what would change if that changed, and the plan for paying for bug reports. Pages read on 2026-12-30.

## Can a GeForce laptop prove what runs on it, or hide a job from its owner?

**No.** Neither NVIDIA's confidential computing nor its GPU attestation covers a GeForce card, desktop or laptop.

| Source | What it says |
|---|---|
| NVIDIA, [Secure AI compatibility matrix](https://www.nvidia.com/en-us/data-center/solutions/confidential-computing/secure-ai-compatibility-matrix/) | All 5,144 rows of the table are H100, H200, H800, B200, B300 and RTX PRO 6000 Blackwell Server Edition. No row is a GeForce card or a laptop part |
| NVIDIA, [Confidential Containers supported platforms](https://docs.nvidia.com/datacenter/cloud-native/confidential-containers/latest/supported-platforms.html) | The same data-centre cards, in hosts with AMD SEV-SNP (Milan, Genoa) or Intel TDX (Emerald or Granite Rapids) server processors, on Ubuntu |
| NVIDIA, [Remote Attestation Service](https://docs.nvidia.com/attestation/cloud-services/latest/nras/nras_introduction.html) | Verifies NVIDIA GPUs; the page lists no products, and the two tables above are what names them |
| Microsoft, [VBS enclaves](https://learn.microsoft.com/en-us/windows/win32/trusted-execution/vbs-enclaves) | A software enclave inside one program's memory (Windows 11 build 26100.2314 or later). Nothing on the page about using a GPU from one |
| Microsoft, [Device health attestation](https://learn.microsoft.com/en-us/windows/security/operating-system-security/system-security/protect-high-value-assets-by-controlling-the-health-of-windows-10-based-devices) and [Azure Attestation](https://learn.microsoft.com/en-us/azure/attestation/overview) | A laptop's TPM can prove how Windows started (Secure Boot, debug mode, BitLocker, virtualization-based security). Nothing about the GPU, and nothing about what programs run afterwards |

So the public promise stays as it is (`web/src/lib/who-can-see.ts`): a host with administrator rights can look at a job on their own laptop.

**The one thing a laptop could do today** is TPM boot attestation. It could refuse hosting to a laptop started with Secure Boot off or with kernel debugging on. It would not stop the owner looking, would not cover our agent or WSL, and needs an attestation service. It isn't worth building until there's an attack it would have stopped.

**What would change if a GeForce laptop could.** It would take all three together: NVIDIA putting confidential computing on GeForce parts, a consumer processor with a confidential virtual machine (NVIDIA's list has only server processors), and Windows giving such a machine the GPU. Then:

- A job would run in a confidential virtual machine, not in our WSL distribution, which shares the GPU with the host's Windows driver. The sandbox work (seccomp, the firewall list, the GPU scrub) would stay, inside it.
- The control plane would check an attestation report before releasing a job's secrets, files and keys to that machine, and refuse one that fails.
- Listings would say which laptops can prove it, matching would keep sensitive jobs to them, and the who-can-see statement, the Terms and the privacy notice would change for those jobs only.
- Evidence that a job ran (ADR 0093) would gain a witness that isn't the laptop's owner.

Look again when NVIDIA's matrix names a GeForce card.

## A bug bounty

Today there is a public policy and private reporting through GitHub (`SECURITY.md`, the website's Security page), with no paid reward. The proposal, for the product owner to decide:

| | Proposal |
|---|---|
| When | Not before real money moves. Start when live payouts are switched on and one outside penetration test has been done and fixed. Invite a few researchers for the first three months, then open it to anyone |
| Scope | What the Security page already covers: the four sites and the API, the Windows host app, the command line and Python SDK. The same things stay out. Testing stays on the researcher's own accounts and laptops |
| Rewards | Critical ₹50,000 (out of the sandbox onto a host, moving money, reading another person's data or files), high ₹20,000, medium ₹5,000, low none. Paid for the first report of a thing, once it's confirmed |
| Cap | ₹2,00,000 a year to begin with; when it's spent, reports are still taken and fixed, and the page says rewards have paused |
| Cost to run | Through GitHub's private reporting, nothing. A bounty platform triages and pays for a fee: ask two for a quote before choosing one |

These amounts are our proposal, not a survey of what others pay. Rewards are payments to people, so before the first one: how they're taxed and what must be collected from the researcher is a question for the CA.
