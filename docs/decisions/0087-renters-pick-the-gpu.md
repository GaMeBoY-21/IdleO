# 0087. Renters see the GPUs and pick one

- **Status:** Accepted (supersedes ADR 0021)
- **Date:** 2026-12-28

## Context

ADR 0021 made renting like calling a ride: say what to run, press one button, and we match the best free GPU. It hid the choice
on purpose, for people who don't know what a fair price is. In use it hid too much. A renter couldn't see what was there, why
one laptop cost more than another, or how reliable it had been, and had to trust us for all of it. The product owner ends it:
renters see the GPUs, compare them and choose.

A marketplace of people's own laptops makes that harder than a list of servers. A laptop goes offline when its owner shuts it;
two renters can want the same one; its price can change between the page and the button; and it sits in somebody's home, so a
listing mustn't lead back to them.

## Decision

**The renter gets exactly the GPU they picked, at the price they saw, or is told plainly that it's gone.** Never another in its
place without a yes. Everything below serves that sentence.

- **The list** is `GET /v1/gpus`, signed in, from the same `Fleet` view matching reads. Each listing has the GPU and its memory,
  the price an hour in the renter's currency, speed, reliability, the average rating once there are 5, internet speed, processor,
  memory, free disk, CUDA version, country, and whether it's free, in use or paused. An offline laptop isn't in it.
- **A listing has a random id of its own**, never the host's, and nothing of the owner's: no name, username, email, city,
  address or IP. A country is new for renters to see, so it's left out unless 3 laptops are in it.
- **What nobody measured or reported says so.** "Not measured yet" and "Not reported" are never guessed, never an example, and
  never count against a laptop in a comparison.
- **Speed is measured, by us, on that laptop:** the job image's own CUDA calculation, for at least a minute, plugged in, with
  nobody using it, as part of the full self-test. The result is kept with its method and date. One far outside what that model
  can do (`api/gpu-speeds.json`) waits for an admin and isn't shown.
- **Renting names the listing and the price seen.** The laptop's row is locked, read again and offered the session in one
  transaction. Of two renters one gets it; the other is refused at once, with up to three like it that are free. A changed price
  is refused with the new one. A refused renter's files and answers stay where they were.
- **Nothing is held while someone browses or uploads.** The page watches whether the GPU is still free and offers another
  before they press Rent.
- **If the laptop goes offline mid-job** the renter has already said what happens: move to a similar one at the same price or
  less (the default), or stop and keep what was saved.
- **People and their own laptops:** nobody rents their own, in the list or by its id. People who blocked each other never see
  each other's. Two accounts that rent mostly to each other, or share a device, a PAN or a UPI ID, go to the abuse queue.
- **"Tell me when one is free"** takes a memory and a price, and tells the person once, by email and in the app.
- **Without `gpu` the API still matches**, as ADR 0015 has it, for scripts that don't care which.

What ADR 0021 decided about the server's price ceiling, services in the catalog, a quote without its input and the GPU's use and
temperature on a session stays as it is.

## Alternatives considered

- **Keeping the match and showing more about it.** The renter would still find out what they got afterwards.
- **Picking a kind of GPU, not a laptop** ("an RTX 4060"). Two of the same model differ in price, speed, internet and how often
  they drop a job, which is what people want to compare. It would also leave us choosing in their place.
- **Holding a laptop for a few minutes.** A held laptop earns its owner nothing and lets anyone lock the list by browsing. An
  honest refusal with others to choose from costs less.
- **A speed from public benchmarks.** It says what a model does on somebody else's desk. A thin laptop at 60 W and a thick one at
  140 W carry the same name.
- **Showing a maker, a count of GPUs, frameworks or latency.** We don't measure them or they're the same everywhere.

## Consequences

- A small marketplace looks small: with two laptops online, the page says two. It's still the truth.
- Nobody can test with one account that both hosts and rents: the end-to-end scripts and `./start.sh` use two.
- A laptop's figures are missing until its app is 0.2.0 or newer and has run a full self-test.
- To watch: how often a pick is refused, and why. If it's often, the list is stale, not the renter slow.
- The speeds in `api/gpu-speeds.json` are the public figures for each model; a model it doesn't name is held for an admin.
- Open question: LEGAL(confirm) whether the privacy page's words about the country are enough before it's shown outside India.
