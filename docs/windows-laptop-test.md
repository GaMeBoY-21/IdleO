# Laptop day

One day, two people: the **friend**, in another city, whose Windows RTX laptop it is, and the **product owner**, on the Mac, on a call with them. Everything runs against the live site (`https://host.idleo.in`; the domain is `deploy/domain.env`'s) and the real release feed, so what passes here is what a host gets.

The friend needs only the first part. Send it to them as it is.

## For the friend

### A few days before: send these seven things

| Send | Where to look |
| --- | --- |
| The GPU's name, and its memory | Task Manager (Ctrl+Shift+Esc) → **Performance** → the **GPU** that says NVIDIA: the name at the top right, **Dedicated GPU memory** below |
| The laptop's memory | Task Manager → **Performance** → **Memory**: the number at the top right |
| Free disk space | File Explorer → **This PC**: "… GB free" under the C: drive |
| Windows: edition, version and build | Settings → **System** → **About** → **Windows specifications** |
| NVIDIA driver version | NVIDIA app → **Drivers** (or NVIDIA Control Panel → **Help** → **System Information**) |
| Wi-Fi speed, down and up | open `https://speed.cloudflare.com` on the laptop: the **Download** and **Upload** numbers |

Then, before the day: run **Windows Update** until it finds nothing more, and restart; in the NVIDIA app, install the newest driver.

### On the day

Plug in the charger, use your home Wi-Fi, and close your games. You'll be needed for about half an hour; after that the laptop works by itself for about three hours, and you only have to leave it plugged in, open and alone. Nobody will ask you for a password.

First: Settings → **System** → **Power** (or **Power & battery**) → **Screen and sleep** → when plugged in, put to sleep: **Never**. Put it back after the day.

| Do | You should see |
| --- | --- |
| Open `https://idleo.in/earn/` and press **Download for Windows** | `IdleO-Setup.exe` in Downloads |
| Open it | A blue window, "Windows protected your PC". Press **More info**, then **Run anyway**. It says so because the app isn't signed with a publisher's certificate yet. |
| Read the first screen. Leave the disk number as it is unless your partner on the call says otherwise. Press **Set up** | Steps ticking. Windows asks once whether to allow changes: **Yes**. |
| If it asks to restart: **Restart now**, and sign in again | Setup opens by itself and carries on. |
| When it says "We opened your browser", **don't sign in there**: copy the address at the top of the browser and send it | The address works for 10 minutes. After that, press **Try again** in setup and send the new one. |
| Wait | "You're set.", and a round IdleO icon by the clock |
| Now leave the laptop alone | If you touch it, IdleO pauses for 10 minutes on purpose. |
| Later, only when asked: move the mouse, pause from the icon, or close the lid | what you're told on the call |

If any screen says something is wrong: press **Send diagnostics** on it, and send the zip it saves in Downloads. It holds no password, no name and no file of yours.

## For the product owner

Stop at the first step whose result isn't the one written, do what its "If it differs" says, and only then carry on. A **FAIL** in step 4 ends the day: no other job runs on that laptop until it's understood.

The friend's laptop, the friend's say: nothing beyond what setup needs, the NVIDIA driver, Windows Update and the sleep setting above; never their password, their `.wslconfig` or their other Linux distributions. Nothing from the laptop goes into a commit: no machine name, user name, serial or Wi-Fi name.

## Before the day

### Check what the friend sent

| What | It must be |
| --- | --- |
| Windows | Windows 11 **25H2** (build 26200.10248 or higher) or **26H2** (26300.10248 or higher). Windows 10 22H2 only with Extended Security Updates (19045.7940). The list is `agent/distro/host-minimums.json` (ADR 0092): read it again the week of the day. |
| NVIDIA driver | 621.47 or newer, below 625.00. Also 616.56 to 619.99, 610.88 to 614.99, 582.78 to 589.99. Never 595.x on a GeForce card. A branch newer than the list can't host until it's added (docs/runbooks/host-minimums.md). |
| GPU | GTX 16 or any RTX, 4 GB or more. **Fine-tune a model** needs 8 GB. |
| Laptop memory | 16 GB or more for **Run your code** and **Fine-tune a model**. An 8 GB laptop is offered GPU tests only, and setup says so. |
| Free disk | 60 GB for setup to start; 100 GB or more to try the 4 GB file (below). |

### Publish, in this order

Each takes the release key, which you keep and type the path of yourself.

1. **The app, version 0.3.0**, from a clean checkout of main: `git status --porcelain` must print nothing, so move untracked folders out first. Check `docs/site/releases/0.3.0/notes.md` still says what's new.

   ```bash
   git switch main && git pull && git status --porcelain
   ```

   ```bash
   IDLEO_RELEASE_KEY=/Volumes/USB/idleo-release.key scripts/go-online/release-app.sh --version 0.3.0 --rollout 100
   ```

   ```bash
   git add docs/site/releases/0.3.0 && git commit -m "record the 0.3.0 app release" && git push
   ```

   Once that push's checks are green:

   ```bash
   gh workflow run release.yml -f version=0.3.0
   ```

2. **The abuse blocklist. Without a signed blocklist no job starts.**

   ```bash
   IDLEO_RELEASE_KEY=/Volumes/USB/idleo-release.key scripts/go-online/blocklist.sh
   ```

3. **The oldest Windows and drivers a laptop may host on:**

   ```bash
   IDLEO_RELEASE_KEY=/Volumes/USB/idleo-release.key scripts/go-online/host-minimums.sh
   ```

### Two accounts, a key each

Nobody can rent their own laptop (ADR 0087), so the laptop belongs to **a second account of yours**, and your usual account books it.

1. Production is up, closed to everyone but invited people (docs/runbooks/going-online.md), and `scripts/nightly-status.sh` is green. **Run your code** and **Fine-tune a model** are on the renter app's Home.
2. Console → **Invites** → **Invite a friend** → renting and hosting, ₹0. Open the link in a private window and sign in with another email of yours (your own with `+laptop` before the `@` will do). Choose a username. Then in that window: `app.idleo.in` → **Account** → **API keys** → a full key. This is the **owner's key**.
3. Your usual account: a verified PAN (Payouts → Verification in the console confirms it), at least ₹500 of credit (docs/runbooks/granting-credits.md) and a full API key. This is the **renter's key**.
4. Put the hostile job where production can check it, as any renter's image is, and make that package public:

   ```bash
   docker buildx build --platform linux/amd64 --provenance=false -t ghcr.io/<you>/hostile:laptop-day --push agent/runner/tests/hostile
   ```

5. Build the command line, and put both keys in the terminal you'll use (never in a file in git):

   ```bash
   (cd cli && cargo build --release)
   ```

   ```bash
   export IDLEO_API_URL=https://api.idleo.in IDLEO_API_KEY=<the renter's key> IDLEO_OWNER_API_KEY=<the owner's key>
   ```

The console may show your two accounts as linked, and, after a few jobs, as a pair that rents only from each other (ADR 0087). It holds nothing and stops nothing: clear it after the day, saying it was your own test. Our own test jobs (ADR 0093) stay off until this laptop passes.

## 1. Install and link

**Friend:** the table above, up to "You're set." Target: under 5 minutes and 3 clicks, without the downloads.

**Product owner:** open the address the friend sends in the private window signed in as the second account. Check that the GPU is theirs, then **Approve and start earning**. It shows another laptop: **This isn't my laptop**, and stop. Then console → Hosts → the laptop: its first self-test is there; don't approve it before step 2 has passed. Console → **Installs** has setup's minutes: **write them down**.

| If | Do |
| --- | --- |
| "Coming soon" on `idleo.in/earn/` | the release isn't published ("Publish", 1) |
| No **Run anyway** button | the laptop is managed by a company or school, or Smart App Control is on. Stop: it can't be used. |
| Setup didn't come back after the restart | open `IdleO-Setup.exe` again: it carries on where it was |
| No icon by the clock | Start menu → IdleO; still none, ask for the newest log in Downloads → **Send diagnostics** |

## 2. The self-test, every check named

**Friend:** leave the laptop alone. **Product owner:** on the host site, signed in as the second account, press **Run self-test** at the bottom of the laptop's page; the console's host page shows the same results.

Every one of these has to say passed. The words in brackets are what each proves.

| Check | Passes with | If it fails |
| --- | --- | --- |
| `distro_registered` | our Linux space is there, as WSL 2 | setup again → **Repair** |
| `lockdown_config` | its settings are exactly ours | setup again → **Repair** |
| `other_linux_apps` | how many other Linux apps there are (never a failure; the owner is told of them) | |
| `windows_current` | Windows' build, at or above `agent/distro/host-minimums.json`'s for its release | Windows Update, restart, again |
| `gpu_driver_current` | the driver's version, at or above its branch's minimum | NVIDIA's app, update, restart, again |
| `kernel_current` | a Linux kernel of 6.18.54.1 or newer | `wsl --update` in a terminal, then again |
| `gpu_visible` | the GPU's name | a laptop in Eco or Integrated graphics mode: switch it to Hybrid or Standard in the maker's app, restart, again |
| `container_runtime`, `runner` | the job runner answers, its rules are loaded, nothing is left from finished sessions | **Send diagnostics**; stop |
| `scratch_encryption` | "opened in … ms": **write both times down**, they are the encryption's cost on this laptop | write down its words; stop. The runner refuses jobs on this laptop, on purpose |
| `gpu_in_container` | the GPU's name and memory inside a job's box; after the job image has downloaded, a real CUDA calculation too | the driver: NVIDIA's app, update, restart, again |
| `lockdown`, `network_lockdown` | the home network can't be reached, and the internet can | a VPN on the laptop: turn it off, again. Without one: stop |
| `gpu_scrub` | the GPU's memory was cleared, with its time: **write it down** | stop: no job runs without it |
| `disk`, `storage_speed` | room for a job, and the line's speed | free up space; a slow line is only a number |
| `gpu_speed` | "… billion calculations a second, after 75 s of work": **write it down**. In the first self-test it says "not measured: the job image isn't downloaded yet"; once the image is here, leave the laptop plugged in and alone for five minutes and it measures by itself (ADR 0087) | write down the words after "not measured"; it's never a failure |

Then, **product owner:** console → Hosts → the laptop → **Approve**. The tray turns green: "Ready for renters". The laptop's page shows nothing under **Jobs it can't take** on a 16 GB laptop with an 8 GB card; on another, it says which job and why: **write it down**.

## 3. The first job: test the GPU

Find the laptop in the renter's list of GPUs, and note its id and its price an hour:

```bash
cli/target/release/idleo gpus
```

```bash
cli/target/release/idleo run cuda-smoke-test --gpu <gpu id> --gpu-price <price> --max-spend 5
```

You should see the job's log with `nvidia-smi` naming the friend's GPU. **Write down** the seconds from Booked to the first log line. If it fails, the session's ending says why in words; keep its id, and stop.

## 4. The hostile run

The most important part of the day: 29 ways a job could try to break out, run as a renter's own job on this laptop. **Friend:** leave it alone; you can hang up. An account books 10 jobs in an hour, so it takes about two and a quarter hours, mostly waiting; keep the Mac awake and online.

```bash
cli/target/release/idleo images submit ghcr.io/<you>/hostile:laptop-day --wait
```

```bash
caffeinate -i agent/runner/tests/hostile/run.sh --verbose --host <laptop id> --gpu <gpu id> --image <image id>
```

The laptop's id is in its page's address on the host site; the image's id is what the first command printed.

**Expected:** 29 rows, 24 PASS, 5 N/A, 0 FAIL, and exit status 0. The five that can't be tried from outside, each with its reason, are:

- 8 and 9 (a memory bomb, a full disk): production's limits are bigger than is kind to try on somebody's laptop. The Mac's run proves them.
- 11, 15 and 16 (another session's things, the encrypted disk from the Linux space's side): they need to be inside the Linux space. The Mac's run proves them, and `scratch_encryption` above proves the real kernel does the encryption.

An N/A is not a pass, and any other N/A is worth asking about. The rows nothing but a laptop can prove are:

| Row | What it proves here for the first time |
| --- | --- |
| 23 | a job can't read what the last one left in the GPU's memory |
| 24 | this laptop's own Linux kernel has the known escapes' fixes |
| 25 | other Linux apps are found, and their owner told |
| 1 to 7, 10, 12 to 14, 17 to 22, 26 to 29 | the same box, under WSL's kernel and Windows' network instead of the Mac's |

**If any row says FAIL: stop.** Copy the whole table, press **Pause** on the laptop's page, ask the friend for **Send diagnostics** (the IdleO window → Settings), and run no job on this laptop.

## 5. Real jobs

**Product owner,** in the renter app, signed in as your usual account: **GPUs** → the laptop → pick the job → **Rent this GPU**, with the laptop left alone. The first job waits for its image to download (several GB, once): **write down** how long.

| Do | You should see | If it differs |
| --- | --- | --- |
| **Run your code**: upload `agent/images/pytorch/tests/project/`, Command `SESSION_PARAM_STEPS=120 SESSION_PARAM_PAUSE=1 python main.py` | Before booking, "Your job gets up to … of memory": about 7 GB on a 16 GB laptop, 12 GB on 32 GB. Then `step 1/120`, a checkpoint every 5 steps, outputs to download, charged by the minute it ran. **Write down** the memory and the seconds from Booked to the first log line. | It failed: the session's ending says why in words; keep its id. |
| While it runs, the friend touches the mouse | Within 2 seconds the tray goes grey. The job saves its progress and stops: "owner returned". | The job carries on: **Send diagnostics**; stop. |
| While another run is going, with the charger in, leave the laptop (sleep set back to its usual time) past that time | It stays awake until the job ends, and sleeps as usual after. (`powercfg /requests` in an administrator's terminal lists `idleo-hostd.exe` while the job runs.) | It slept: write down Settings → System → Power, and send diagnostics. |
| Run it once more and close the lid | The laptop sleeps. The job is asked to save first (Windows gives about 2 seconds, so it may not finish); within 2 minutes the session ends by itself and nothing after the lid closed is charged. Open the lid: "Ready for renters" within seconds. | Charged past the sleep, or offline for more than a minute after: keep the session's id, send diagnostics. |
| With an 8 GB GPU: **Fine-tune a model**, with a model folder (start with a few hundred MB) and a JSONL of examples | The model loads on the GPU, the loss falls, and "You get" has `adapter_model.safetensors`. No "out of memory". **Write down** the model's size and how long it took. | "out of memory": write down the model's size and the memory the booking said; it's what ADR 0096 couldn't measure without a GPU. |
| If that passed and there's time, the same with the largest model you'd offer it (a 7 to 8 GB folder) | The same. | The same. |
| Run your code, Command `python -c "import urllib.request as u; print(u.urlopen('https://pypi.org/simple/pip/').status)"`, then the same with `https://example.com` | 200, then a name that doesn't exist: a job reaches only the sites on its list. The session's page says which. | Both open, or neither: stop; it is row 27 failing. |
| **A 4 GB file** (below), as **Run your code**'s data | The job prints 4294967296. **Write down** the minutes to upload it from the Mac, and the minutes from Booked to the first log line: that's the time it takes to reach the laptop. | "too little disk free": set the disk limit to 60 GB or more in the IdleO window → Limits, and write that down. |
| Task Manager on the laptop while a job runs (the friend reads it out) | **write down** the memory of `VmmemWSL` and of `idleo-tray` | |

The 4 GB file, and the job that counts it:

```bash
mkdir -p ~/idleo-4gb/code ~/idleo-4gb/data && mkfile 4g ~/idleo-4gb/data/four-gb.bin && echo 'import os,pathlib; print(sum(f.stat().st_size for f in pathlib.Path(os.environ["SESSION_INPUT_DATA_DIR"]).rglob("*") if f.is_file()))' > ~/idleo-4gb/code/main.py
```

```bash
cli/target/release/idleo run run-your-code --input code=$HOME/idleo-4gb/code --input data=$HOME/idleo-4gb/data --param command="python main.py" --gpu <gpu id> --gpu-price <price> --max-spend 20
```

After the day, look at the laptop's page: nothing should be under **Jobs it can't take** that wasn't there before the jobs. The Linux space's disk only grows (`%LOCALAPPDATA%\IdleO\wsl`): **write down** its size.

## A large file (ADR 0097)

The Mac proves the downloader against its own storage behind a slow proxy. Only a laptop on a home line shows it over Wi-Fi, through WSL's network and onto the real encrypted disk. **Run your code**: upload `agent/images/pytorch/tests/project/` as the code and one file of at least 5 GB as the data (`head -c 5000000000 /dev/urandom > big.bin`; note its `shasum -a 256 big.bin`), Command `sha256sum "$SESSION_INPUT_DATA_DIR"/big.bin`, maximum runtime 30 minutes. After the jobs above, a new install's 40 GB disk limit can be too small for this one: set 60 GB or more in the IdleO window → Limits first, and write that down.

| Do | You should see | If it differs |
| --- | --- | --- |
| Book it and leave the laptop alone | The session's page says "Copying your files to the laptop · N of 5.0 GB" (4.7 GB as the page counts it) and N keeps growing. The log prints your file's SHA-256. **Pass:** the hashes match, and the copy wasn't cut off, however long it took. **Write down** its minutes and the line's speed. | `input_unavailable` or `start_timeout`: keep the session's id, send diagnostics. |
| Again, and halfway turn the laptop's Wi-Fi off for one minute, then on | N stops, then carries on from where it was, not from 0, and the job runs. **Pass:** one attempt, and the hash matches. | It started again from 0, or the session ended: write down what N was, send diagnostics. |
| Again, and leave the laptop past its usual sleep time while it copies | It stays awake until the job ends. **Pass:** it didn't sleep during the copy. | It slept: write down Settings → System → Power, send diagnostics. |

## Renting while the files go up (ADR 0104)

The Mac proves this against its own storage with its line slowed. Only a laptop on a home line shows thousands of small downloads over Wi-Fi, through WSL's network, onto the real encrypted disk. Use the large file above (or 14 GB if the disk limit allows), with the app release that can copy files while they upload.

| Do | Pass |
| --- | --- |
| **Product owner:** in the browser, choose the file as **Run your code**'s data, watch **Rent this GPU** and press it as soon as it says "You can rent in about … min". Keep the tab open. | It's rented by itself when it opens. The session's page shows "Your files are still going up" with a percentage, and "Copying your files to the laptop" grows before the upload ends. The job starts within a few minutes of the last byte going up, and its SHA-256 matches. **Write down** the minutes from choosing the file to the job starting, and both lines' speeds. |
| Book again, and close the tab while the upload is about half way (the browser asks first). | Within 3 minutes the session ends, saying the upload stopped. Nothing is charged, the laptop is free, and its standing on the host site is unchanged. Choosing the same file again carries on where it stopped. |
| Book again, and switch the laptop's Wi-Fi off for 30 seconds while it copies. | It carries on, and the SHA-256 still matches. With Wi-Fi off for more than 5 minutes instead, the session ends or moves, and the renter pays nothing for the wait. |

## With a second laptop: a job carries on (ADR 0095)

Only two real laptops show this. Link both to your second account, on the same GPU class. **Run your code**: upload `sdk/python/examples/`, Command `STEP_SECONDS=1 python checkpoint_pytorch.py`. `tests/resume.py` proves the losses match on a CPU; a GPU's arithmetic isn't exact, so here **write down** how far the losses differ from a run left alone.

| Do | You should see | If it differs |
| --- | --- | --- |
| After the second checkpoint, the friend touches the first laptop's mouse | The job saves and stops; the other laptop carries it on: its log says `carrying on from step N`, and the session's page lists the checkpoint with the first laptop's GPU, driver and memory. | It started from step 1: keep the session's id. |
| Again, and hold the first laptop's power button until it's off | Within 3 minutes the second laptop carries it on from the newest saved checkpoint. Nothing after that checkpoint is charged. | Charged past it, or it began again: keep the session's id. |
| Again, and **Restart** Windows from the Start menu | Whether the job saved before Windows closed it: **write down** yes or no, and the seconds until the second laptop started. Windows gives about 5 seconds, so no is possible; the job then carries on from the checkpoint before. | The restart hangs on IdleO, or the job never moves: send diagnostics. |
| Turn the first laptop's Wi-Fi off for 80 seconds, then on | The job's log says it was asked to save a checkpoint; it carries on on the same laptop, one attempt. | It moved or ended: **write down** how long the Wi-Fi was off. |

## 6. Pause, update, roll back

| Do | You should see | If it differs |
| --- | --- | --- |
| **Friend:** tray → **Pause for 1 hour**, then **Resume** | The laptop's page says paused, with the time, then ready, within seconds each way. The same from the page's own Pause. | Send diagnostics. |
| **Product owner:** publish `--version 0.3.1 --rollout 100` from main, as in "Before the day", then console → **Fleet** → **Widen** to 100% | Within minutes the tray says "Update ready · installs when idle", then the icon goes and comes back; the window's Settings say "Updated to v0.3.1". Its page and the console's host page show 0.3.1, "Last update: installed". | "Failed verification" on the host page: the release wasn't signed with the key in `agent/release-keys/`; an update that isn't is refused, always. |
| **Product owner:** publish `0.3.2` and widen it. **Friend:** when the tray says "Update ready", turn Wi-Fi **off**, leave the laptop alone for 10 minutes, then turn it on | The new version can't confirm itself without IdleO, so 5 minutes after it starts the old one is put back. Once on Wi-Fi: 0.3.1 again, and "Last update: rolled back" on the host page. | Still 0.3.2: it was confirmed before Wi-Fi went off; publish 0.3.3 and try once more. |

The control plane doesn't offer a rolled-back version to that laptop again.

## 7. Uninstall, and nothing is left

Only if the friend doesn't want to keep hosting. **Friend:** Settings → Apps → Installed apps → **IdleO** → **Uninstall**. If a job is running it asks first; choose to remove the earnings history too.

"IdleO is removed." and "Nothing is left on your laptop. (WSL stays: it's part of Windows.)"

Then paste this into PowerShell. It prints one line for everything it finds, and nothing but "done" when there's nothing:

```powershell
$found = @()
$found += "$env:LOCALAPPDATA\Programs\IdleO", "$env:LOCALAPPDATA\IdleO", "$env:ProgramData\IdleO", "$env:APPDATA\Microsoft\Windows\Start Menu\Programs\IdleO.lnk", "$env:TEMP\IdleO-Setup-WebView", "$env:TEMP\idleo-uninstall-*.exe" | Where-Object { Test-Path $_ }
$found += "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\IdleO", "HKCU:\Software\Classes\idleo" | Where-Object { Test-Path $_ }
foreach ($run in "Run", "RunOnce") { $found += (Get-Item "HKCU:\Software\Microsoft\Windows\CurrentVersion\$run").Property | Where-Object { $_ -like "IdleO*" } }
$found += Get-ScheduledTask | Where-Object TaskName -like "*IdleO*" | ForEach-Object TaskName
$found += Get-Process idleo* -ErrorAction SilentlyContinue | ForEach-Object Name
$env:WSL_UTF8 = 1; $found += wsl -l -q | Where-Object { $_ -like "IdleO-*" }
$found; "done"
```

| You should see | If it differs |
| --- | --- |
| Only "done". The Linux space's line matters most: Windows' own CI proves the rest on every push, and only a laptop proves that the Linux space and its disk go. | Copy the lines. An `IdleO-…` one: `wsl --unregister <that name>` removes it; the other folders can be deleted by hand. |
| The laptop's page on the host site says it was removed. | Remove it there. |

## On a small card: 4 or 6 GB, or a GTX 16 (ADR 0085)

Everything above holds, and these are what only a real small card shows. Needs the app at 0.3.0 or newer.

| Do | You should see | If not |
| --- | --- | --- |
| Run setup on it | It carries on past "Checking your laptop"; the laptop's page names the card and its memory. | **Send diagnostics**: `system.txt` says what the driver reported. |
| `gpu_scrub` in the self-test, with the desktop and a browser open | Passed. "cleared N MiB" is the card's whole memory less what Windows is using: compare it with Task Manager → Performance → GPU → Dedicated GPU memory. **Write down both.** | Passed with far less than was free, or failed: don't approve the laptop. |
| **Product owner:** book Use my own image at 4 GB on it, printing `torch.cuda.mem_get_info()` | The booking names the card first and says part of the memory is used by the laptop. **Write down the free memory**: it's what a 4 GB job really gets. | |
| Book the same at 8 GB with no other laptop online | "No GPU is free": never this laptop. | Stop, and take the laptop offline: this is the one thing that must never happen. |
| Fine-tune a model | Never offered to it: it asks for 8 GB. | The same. |
| On a GTX 16: the same small training step in fp32 and in fp16 | fp32 gives a finite loss. fp16 may give NaN: **write it down**. | |
| A machine with two NVIDIA cards, one too old or too small | The laptop's page names only the one that counts, and a job's `nvidia-smi` may list both but `torch.cuda.device_count()` is 1 and names that one. | Take it offline. |

## What to send, and what to write down

- **Send diagnostics** (the IdleO window → Settings, or any setup screen that stopped) saves one zip in Downloads. It holds every log, each self-test's checks, the settings, what WSL and the NVIDIA driver say about themselves and the job runner's own log, and no key, no name and nothing of a renter's. One zip, taken at the moment something went wrong, should be all it takes.
- Save the day's numbers in `private/reports/laptop-day.md` as you go (never committed): the GPU, its memory, the laptop's memory, Windows build, driver, WSL's version, networking mode and kernel; setup's minutes and clicks; `scratch_encryption`'s two times and `gpu_scrub`'s; the memory a job gets; the seconds from Booked to the first log line; the 4 GB file's times; the friend's speeds; the hostile table.
- When everything here passes, our test jobs may be turned on (docs/runbooks/test-jobs.md).
- Measuring a stronger wall than WSL round a job is a separate day (`private/next-prompts/laptop-isolation.md`), not this one.

## What CI can't prove, and this day does

The Windows CI job installs, updates, rolls back and uninstalls the real programs on every push, with WSL and the GPU stood in for. Only a real laptop shows: WSL's own install, its administrator prompt and its restart; the real kernel, encryption and GPU; sleep, hibernate, the lid and Fast Startup; a hybrid-graphics laptop; mirrored networking; and the Linux space's disk being deleted.

## Stop, checks, health, restarts and disk (ADR 0107)

| Do | You should see | If not |
| --- | --- | --- |
| Press **Stop now** in the window while a job runs, then again with Wi-Fi off | The job ends at once both times, and no job is taken until **Turn back on**. | Note how long it took. |
| Leave it idle and plugged in for 20 minutes | **This laptop's health** appears. **Write down** the first minute, the steady speed, the power and its limit. | Send diagnostics. |
| Unplug it while a measurement or a job runs | The health line says battery, or the job stops as it already did. | **Write it down**: NVML's reason may differ by card. |
| Turn on mirrored networking in `.wslconfig` after setup, then `wsl --shutdown` | No new job, and the window says how to turn it back. Turn it off again. | |
| With a Windows update waiting for a restart | The window and the host site say a restart is waiting. | Note what Windows Update showed. |
| Restart Windows during a job | The job saves and moves; after sign-in IdleO comes back by itself. | **Write down** whether a checkpoint landed first. |
| End `idleo-launcher` in Task Manager during a job, then start IdleO | One `idleo-hostd` runs, not two, and the job carries on. | |
| `wsl --terminate` our distribution during a job | The job moves to another laptop within half a minute; the unsaved minutes aren't charged. | |
| **Clean up**, with no job running | It ends with what it freed, the Linux disk is smaller, and the self-test still passes. **Write down** the sizes and the minutes it took. | Keep `%LOCALAPPDATA%\IdleO\shrink\` and send diagnostics. |
| End `idleo-hostd` in Task Manager during a Clean up | At its next start the Linux space is there again. | Keep the `shrink` folder. |

## If there's time: the window, the tray and notifications (ADR 0061)

Set Windows to dark, then light, and the display to 100%, 150% and 200% (Settings → System → Display) for the first rows.

| Do | You should see |
| --- | --- |
| Look at the tray icon on a dark and then a light taskbar, at 100%, 150% and 200% | A crisp round icon at each scale, never blurry. Its shape says the state: a ring when ready, a triangle running a job, two bars paused, a clock waiting for checks, a cross offline, an exclamation mark a problem, an arrow up when an update is ready. |
| Hover the icon | A tooltip with the state in words, for example "Ready for renters". |
| Left-click the icon | A 400 × 600 window with a normal title bar opens above the icon, on the Now tab. Click anywhere else: it closes. Click the icon again: it opens again (not a flicker). |
| Right-click the icon | The menu: the state, **Pause** and **Pause for 1 hour** (or **Resume**), **Open IdleO**, **Host site**, **Help**, **Quit IdleO**. |
| Start menu → IdleO | The same window opens. With IdleO not running, it starts it first. |
| Press Tab and Shift+Tab through the window, and use the arrow keys on the tabs; turn on Narrator (Win+Ctrl+Enter) | A visible focus ring everywhere; every control is read with its name and state ("Pause hosting, switch, off"); the tabs are read as tabs. |
| Windows Settings → Accessibility → Visual effects → Animations off | The window's spinner and switch stop moving. |
| Now tab: the pause switch, then **For 1 hour**, **Until tomorrow, 9 am**, **Until I resume** | Each pauses (the web shows it, with the time); the switch turns on; turning it off resumes. |
| Run a real job (above) and watch Now | "Running a job · N min", the GPU's temperature and use, today's and this week's earnings, the next payout date (a Monday), and never anything of the renter's. |
| Schedule tab: **Set hours**, choose hours that don't include now | Within seconds the tray goes grey: "Paused · outside your hours", and a running job saves its progress and stops. Choose hours that include now: it carries on by itself, with no 10-minute wait. |
| Schedule tab: **Only on mains power**, then unplug | Within seconds: "Paused · on battery". Plug in: it waits the "start again after" time. |
| Schedule tab: **Not on metered connections**, then set the Wi-Fi to metered (Settings → Network → the connection → Metered) | "Paused · on a metered connection", and no job image downloads. Switch it back: it carries on at once. |
| Limits tab: set the temperature to 60 °C while a game or a stress test heats the GPU | Within seconds: "Paused · the GPU is too hot"; once five degrees cooler, it carries on by itself. After 2 minutes hot, a toast says so. |
| Limits tab: set the disk limit under what the Linux space uses now (check `%LOCALAPPDATA%\IdleO\wsl`) | "Paused · the disk limit is reached". Old job images are removed by themselves before that. |
| Earnings tab | Today, this week, this month, the last jobs (length and earnings only), and **See everything on the host site**. Turn off Wi-Fi: it still shows them, with "Last updated N min ago". |
| Settings tab: switch **Start with Windows** off, sign out and in; then on, sign out and in | Off: IdleO doesn't start. On: it starts by itself within seconds of signing in. |
| Settings tab: switch a notification off, then cause it | No toast for that kind; the others still come. Windows' Focus assist on: toasts wait in the Action Center. |
| Settings tab: **Theme** Light, Dark, Follow Windows | The window changes at once. |
| Toasts: first link and approve ("You're live"); the first job; touch the mouse during a job ("IdleO paused a job", once a day at most); an update installing ("IdleO updated"); a payout (after Monday 10:00 India time, with payouts on); unplug the charger for a driver or disk problem | Each toast appears; clicking it opens the window on the right tab (Now, Now, Now, Settings, Earnings, and the problem's tab). |
| Close the lid (sleep), open it 2 minutes later, on the same Wi-Fi | The tray shows Offline for a moment and "Ready for renters" again within seconds. A job that was running was saved and handed over (the owner-returned path). |
| Switch Wi-Fi, connect a VPN, turn on a phone hotspot | It reconnects each time within a few seconds, with a longer wait only if the network stays down (check `%LOCALAPPDATA%\IdleO\logs\hostd.log` for the retries: never one a second). |
| Restart Windows for an update | After signing in, the tray icon and the agent are back by themselves. |
| End `idleo-hostd.exe` in Task Manager three times within 10 minutes | The launcher restarts it each time (waiting longer each time); after the third the tray shows "IdleO keeps stopping" with **Send diagnostics** in the window (Now and Settings), and a toast. After 10 quiet minutes the problem goes. |
| **Send diagnostics** (the window's Settings tab, or a failure screen in setup) | A zip in Downloads, shown in Explorer: logs, settings and a few lines about the laptop; no name, no computer name, no keys. Open it and search for your Windows user name: nothing. |
| `%LOCALAPPDATA%\IdleO\logs` after a few days | Each log a few MB at most (`hostd.log`, `hostd.log.1`, `.2`; the same for `tray.log`). |
| Right-click the tray icon → **Quit IdleO**, with a job running | "A renter's job is running. It'll save its progress and stop within 2 minutes." Stop it and quit: the tray, the agent and the launcher all end, and nothing comes back until the next sign-in. |
| Window → Settings → **Remove IdleO**, or Settings → Apps → IdleO → Uninstall | It asks whether to keep the earnings history on this laptop. Afterwards `%LOCALAPPDATA%\Programs\IdleO` and `%LOCALAPPDATA%\IdleO` are gone (or hold only the earnings history, if you kept it), the Start menu item, the Run entry, `HKCU\Software\Classes\idleo` and the `IdleO-…` WSL distribution are gone, and the machine on the web shows as removed. |

## If there's time: setup's failure screens

`IdleO-Setup-Demo.exe` (made by `scripts/build-windows.sh`) walks through every screen with pretend progress and changes nothing: its title bar says "Demo". The same screens are on the Mac in the browser: `cd agent && cargo run -p setup --example preview`, then open `agent/target/preview/index.html`.

| Do | You should see |
| --- | --- |
| A laptop with virtualization off in the BIOS | "Virtualization is off", the steps, and **Check again**; **Show me how for my laptop** opens the right page. Turn it on, come back, **Check again**: it carries on. |
| Less than 60 GB free on C: | "Not enough free space", naming the drive and how much to free; **Open Storage settings**; it carries on by itself when there's room. |
| On battery | "Plug in your laptop"; it carries on by itself when plugged in. |
| Wi-Fi off during the download | "Connection lost · trying again in 2 s", 4 s, 8 s, then "Check your connection" with **Try again**; turning Wi-Fi on resumes the download from where it stopped. With a proxy set in Windows, the screen says so. |
| The download's speed | MB, a bar, and "about N min left". |
| An antivirus that blocks `idleo-distro.tar.gz` or a program | "Your antivirus blocked a file", naming it; allow it, **Try again**. |
| Restart Windows when setup asks | After you sign in, setup opens by itself and carries on from where it was, without starting over. |
| Kill `IdleO-Setup.exe` at each step (Task Manager) and open it again | It offers **Repair** and carries on from the step that didn't finish, never from the start. Run it twice more: the same good install. |
| Open `IdleO-Setup.exe` on an installed laptop | **Open IdleO** and **Repair**. |
| Windows in S mode, an ARM laptop, a card older than the GTX 16 series, one with under 4 GB, an old driver, no NVIDIA driver | Each has its own plain screen, the two cards named with why; only the old driver and no driver carry on by themselves, with a link to NVIDIA's driver page. |
| **Send diagnostics** on any failure screen | A scrubbed zip in Downloads, and "Show in folder". |
| Turn off a hybrid laptop's NVIDIA GPU (Eco or Integrated mode) | A screen that names the Eco or Integrated mode, and it carries on by itself once the GPU is back. |
| `networkingMode=mirrored` in `%USERPROFILE%\.wslconfig` | A screen that names the line to change, before anything is installed. |
| The same line added on a laptop that hosts already, then `wsl --shutdown` | Within a minute or two the window says "WSL shares Windows' network" and the host site "Fix needed", and no new job comes. Take the line out: it still says so until WSL restarts, then hosting carries on by itself. In the log, `WSL runs nat networking` shows that `wslinfo` answers in our distribution. |
| Set the clock two days ahead | "Your laptop's clock is wrong", with **Open Date & time settings**; it carries on by itself once it's right. With IdleO installed, the window says the same. |
| Sign in to a second Windows account and run setup there | It says the other account already hosts on this laptop, and stops. |

## On a development stack instead

`./start.sh --lan --real-runner` on a Mac on the same Wi-Fi serves a development build (the address it prints replaces `host.idleo.in`; docs/runbooks/local-stack.md). There, `scripts/install-report.sh` prints every install's steps, reasons and self-test; setup's failure screens can keep the install for troubleshooting; the hostile run needs no `--image` (26 PASS, 3 N/A); and `IDLEO_TEST_FAIL_TRIAL=1 scripts/release/publish.sh --dev --version <next> --rollout 100` makes a version that never confirms itself.
