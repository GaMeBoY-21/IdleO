# 0085. NVIDIA cards with 4 GB or more may host, from Turing on

- **Status:** Accepted
- **Date:** 2026-12-26

## Context

Setup took only a card with "RTX" in its name and 8 GB, so most gaming laptops sold in India, with an RTX 3050 or a GTX 1650, couldn't host. The smallest GPU class was 8 GB (ADR 0022), so nothing could be booked on less either.

One thing matters more than a larger fleet: a renter must never get a card their job can't run on. Setup alone couldn't promise that. The agent reported every NVIDIA card in the machine and the control plane matched the largest, whatever its age; `idleo-agent link` checks nothing; and a job's container sees every card there is.

## Decision

**The rule.** An NVIDIA card may host if its CUDA compute capability is 7.5 (Turing: the GTX 16 and RTX 20 series) or higher and it has 4 GB of memory or more, both as its driver says, never by its name. If the driver doesn't say, the card is refused: it's never guessed at. Memory is counted in thousands of MB as `GpuClasses` always has, so 4 GB is 4,000 MB and a card reporting 4,094 is one.

**Why Turing.** The job image is built for CUDA 12.8, and PyTorch's builds for it dropped Maxwell and Pascal: a GTX 1060 has 6 GB and can't start the job. **Why 4 GB.** It's what the cheapest such laptops have, and enough to learn on and to train small models. Under it the desktop leaves too little.

**One copy.** `api/gpu-classes.json` holds the capability, the classes (4, 6, 8, 12, 16, 24 GB) and what a GB counts as. The Windows app, the control plane, the web app, the website, the CLI and the SDK read it.

**The rule holds in three places,** so no one of them has to be trusted:
- Setup names the card and says why it's too old, or how much memory it has and that 4 GB is the least. A driver that doesn't answer gets a screen of its own, which carries on once it does.
- The agent links, reports and reads only the cards that count. On a machine with more than one NVIDIA card, a job is told which it may use (`CUDA_VISIBLE_DEVICES`, in PCI order, the largest first). The job runner does that, so the Linux image is 0.4.1: it has to go out with the app that needs it.
- The control plane matches, quotes and suggests a price only on a card that counts (`GpuCards.MAY_HOST`).

**What each new class is for.** 4 GB: learning PyTorch and CUDA, classic machine learning, small models of the renter's own. 6 GB: the same with more room, and fine-tuning the smallest models with the renter's own code. The suggested prices are 4 to 7 and 6 to 11 paise a minute, settings like the others.

**Every template's minimum, decided again:**

| Template | Before | Now | Why |
| --- | --- | --- | --- |
| CUDA smoke test, and the development test jobs | 1,024 MB | 1,024 MB | It only asks the driver for the card's name; any card that hosts runs it |
| Run your code | 4,096 MB | 4,000 MB | The renter's own code, and the renter picks the size. 4,096 would have refused a 4 GB card that reports 4,094 |
| Use my own image | 4,096 MB | 4,000 MB | The same |
| Fine-tune a model | 6,144 MB | 8,000 MB | Until now it could only run on 8 GB. It has never been measured on less, and it uses half precision, which GTX 16 cards are known to get wrong |
| The development job no host can take | 24,000 MB | 24,000 MB | Unchanged |

**A booking that names no memory** asks for the size its template's question starts at (8 GB), not the template's minimum. Without that, every script written before today would have moved from an 8 GB card to a 4 GB one.

**What the renter is told before booking.** The quote names the cards that fit now (`gpuModels`), and the booking screen shows them. For 4 and 6 GB it says that part of the memory is used by the laptop itself, and that GTX 16 cards can fail in half precision.

## Alternatives considered

- **Judge by name** ("RTX", or a list of models): there are RTX 2050s and MX cards with the same chips, and a list is out of date with every launch. The driver knows.
- **Pascal too:** a second job image on an older CUDA, built, scanned and pulled for cards whose support is ending.
- **3 GB and 2 GB cards:** Windows' own use leaves too little to be worth renting.
- **Fine-tuning at 6 GB:** likely possible with a smaller batch. Not until it has been measured on a real card.
- **Only setup checks:** any other way of linking would pass, and so would a second, older card.

## Consequences

- An 8 GB host, its price and its jobs are as they were.
- A control plane never offers work to a host whose agent reports no compute capability. Every released agent reports it.
- A smaller card fits fewer jobs and earns less an hour, and the pages for hosts have to say so. They keep saying 8 GB until version 0.2.0 of the Windows app is out, since the released one turns them away.

**Not proven yet,** and listed in docs/windows-laptop-test.md for a real small card: that the memory wipe (ADR 0081) covers a 4 GB card while the desktop holds part of it, how much memory a job really gets there, half precision on a GTX 16, and which card a job sees on a machine with two.

Open question: the services ask for 12 GB of the laptop's own memory, and a host lends half of it unless its owner says otherwise, so a laptop with under 24 GB declines them. Most laptops with a 4 or 6 GB card have 8 or 16. That was so for 8 GB cards too, and is decided apart from this.
