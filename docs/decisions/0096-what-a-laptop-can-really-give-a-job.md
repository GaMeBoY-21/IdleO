# 0096. A job gets what the laptop really has

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

The three services people come for ("Fine-tune a model", "Run your code", "Use my own image") asked for 12,288 MB of the laptop's memory. An app lends a share of the laptop's memory, half unless its owner says otherwise, so a 16 GB laptop declined them all (the open question of ADR 0085). Lending more didn't help: the jobs run in WSL 2's Linux, which Windows gives half of the laptop's memory unless the owner's `.wslconfig` says otherwise, so a job allowed 90% of 16 GB would have been killed by Linux.

The app also installs with a 40 GB disk limit, and the fine-tune asked for 40 GB of scratch besides the renter's files, so it fitted no new install.

## Decision

**Memory.** The most one job gets is the smaller of the owner's share and what the Linux side really has less 1,024 MB for Linux and the runner. The runner says what Linux has; the app reports it (`MachineInfo.linux_memory_mb`, also on a later heartbeat when it changes) and decides offers with the same function (`Limits::memory_to_offer_mb`). The control plane works it out the same way (`GpuNeeds.lends`); an app too old to say is taken to have half, so what it is offered is never more than it accepts.

A template has a most (`memory_mb`) and may have a least (`min_memory_mb`). Matching asks for the least; the offer carries what that laptop lends, held to the most, and each attempt keeps it, so a job that moves is only offered a laptop that gives it as much as its first did. The listing and the booking screen say how much that is.

The least is **6,000 MB** for the three services. Measured with `finetune.py` under that limit (`--memory 6000m`, no swap), on the image's CPU build: a 0.78 billion parameter model in half precision (exit 0, no out-of-memory kill, anonymous and shared memory 4.7 GB at most), and a 3.8 billion parameter model loaded in 4-bit as the GPU path loads it, about the largest an 8 GB card takes (the same, 4.6 GB, with the weights in ordinary memory where a laptop has them on the card). Not measured on a GPU: CUDA's own memory, which docs/windows-laptop-test.md has a row for.

`api/lent-memory.json` is one table of laptops, 8 to 32 GB, answered alike by the control plane's and the app's tests. We never touch `.wslconfig`, and never ask an owner to.

**Disk.** What a laptop says is free is its owner's limit less what the Linux space already takes, and the job image takes most of it: 7.2 GB as downloaded and 12.4 GB unpacked, both of which containerd keeps, 19.5 GB in all, beside about 1 GB of the distribution. Of a 40 GB limit that leaves about 20 GB, so:

- The fine-tune asks for 6 GB of scratch, not 40. It writes a LoRA adapter and its checkpoints, 0.9 GB at most for the 3.8 billion parameter run.
- "Run your code" and "Use my own image" ask for 10 GB, not 20: at 20 GB neither fitted a 40 GB limit once the image was there.
- Setup picks the disk limit: a quarter of the free space, at least 40 GB and at most 200, shown and changeable before anything is installed; an owner who already has settings keeps theirs.

**What the owner is told.** Their laptop's page lists each service it can't take and what would change that (`GET /v1/hosts/{hostId}/jobs`, judged by `GpuNeeds.missing` alone), and setup says before installing when the laptop's memory rules out the services.

## Alternatives considered

- **Raising WSL's memory in `.wslconfig`.** It is the owner's file and every Linux they have runs under it. Lost.
- **Lowering every template to one smaller figure.** A 32 GB laptop would then give a job 6 GB for nothing. Least and most keeps what a big laptop has.
- **Trusting the owner's share.** It is what an older app says, and it can be far above what Linux has.

## Consequences

A 16 GB laptop can take all three services on the settings it installs with. An 8 GB laptop takes only the GPU test, and is told so. A job now gets different memory on different laptops, so a renter's program that needs 12 GB must check what it has; the screen says what it will get before renting. A very large training file is still read into memory whole and can run out of it, on any laptop. A job that writes more than its scratch space fails, at a lower figure than before.

Open question: the Linux space's disk file only ever grows, and its whole size counts against the limit, so after a job with large files a laptop at 40 GB offers less room than it has. Measuring what is used inside it instead needs the runner to report it.

Open question: nothing has run on a Windows laptop with a GPU yet.
