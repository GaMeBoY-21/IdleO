# Laptop day

One script, in order, for two people: the **friend** whose Windows RTX laptop it is, and the **product owner**, on the Mac. Everything runs against production (`https://host.idleo.in`; the domain is `deploy/domain.env`'s), so what passes here is what a host gets.

Stop at the first step whose result isn't the one written, do what its "If it differs" says, and only then carry on. A **FAIL** in step 3 ends the day: no renter's job runs on that laptop until it's understood.

Give the friend the parts marked **Friend**. Nothing there needs a terminal except one check in step 6.

## Before the day

**Product owner:**

1. Production is up and closed to everyone but invited people (docs/runbooks/going-online.md), and `scripts/nightly-status.sh` is green.
2. Publish the Windows app **from main**, never from an older checkout: `git switch main && git pull`, then
   `IDLEO_RELEASE_KEY=<the key> scripts/go-online/release-app.sh --version 0.1.0 --rollout 100` and the workflow it names. Every fix the laptop needs is already in main.
3. Publish the abuse blocklist: `IDLEO_RELEASE_KEY=<the key> scripts/go-online/blocklist.sh` (docs/runbooks/abuse.md), and the oldest Windows and drivers a laptop may host on, the same way: `scripts/go-online/host-minimums.sh` (docs/runbooks/host-minimums.md).
4. Publish the jobs renters run, if **Run your code** and **Fine-tune a model** aren't on the renter app's Home yet: going-online.md, "Launch day, in order", step 5. Step 4 below runs both.
5. Put the hostile job where production can check it, as any renter's image is:
   `docker buildx build --platform linux/amd64 --provenance=false -t ghcr.io/<you>/hostile:laptop-day --push agent/runner/tests/hostile`, and make that package public.
6. In your own account on the renter app: a verified PAN (Payouts → Verification in the console confirms it), some credit (docs/runbooks/granting-credits.md) and a full API key (Account, API keys).
7. Invite the friend (docs/runbooks/invites.md).

**Friend:**

- Windows 11, or Windows 10 22H2, up to date; an NVIDIA RTX GPU with at least 8 GB (a smaller card can't run step 4's fine-tune; it has a section of its own below); 60 GB free; the charger; your home Wi-Fi.
- If Windows Update is waiting for a restart, restart first.
- About three hours in which you don't need the laptop. While you touch it, IdleO pauses, on purpose, for 10 minutes: that is right, and it is why steps 2 to 4 say to leave it alone.

## 1. Download, install and link

**Friend,** with the product owner beside them or on a call. Target: under 5 minutes and 3 clicks, without the downloads.

For the day, the laptop belongs to the **product owner's** account: step 3 can only aim its jobs at a machine of the account that books them. So the product owner signs in on the laptop's browser first, in a private window, and closes it after the approval. Afterwards the friend links the laptop to their own account by installing again.

| Do | You should see | If it differs |
| --- | --- | --- |
| Open `https://host.idleo.in`, then **Add a laptop** → **Download for Windows** | The button names a version and a size. `IdleO-Setup.exe` lands in Downloads. | "Coming soon": the release isn't published (product owner, "Before the day", 2). |
| Open `IdleO-Setup.exe` | A blue window, "Windows protected your PC". Press **More info**, then **Run anyway**. It says so because the app isn't signed with a publisher's certificate yet. | No **Run anyway** button: the laptop is managed by a company or school, or Smart App Control is on. Stop: this laptop can't be used. |
| Read the first screen, then **Set up** | "Setting up", each step ticking. Before Windows asks for an administrator, a screen says why; then Windows' own prompt, once. | The prompt was declined: the same screen again, **Continue** asks again. |
| If it asks to restart, **Restart now**, and sign in again | Setup opens by itself and carries on. | It didn't open: open `IdleO-Setup.exe` again; it carries on from where it was. |
| If a screen names something to fix | One screen, plain words, one button. Fix it, and setup carries on by itself or with **Check again**. | **Send diagnostics** on that screen, and send the zip to the product owner. |
| "We opened your browser. Approve this laptop there." | The browser shows this laptop, its GPU and a price. Check that it is yours, then **Approve and start earning**. | It shows another laptop: **This isn't my laptop**, and stop. |
| Back in the app | "You're set." and "We check every new laptop before it goes live." The IdleO icon is by the clock. | No icon: open IdleO from the Start menu. Still none: Downloads → open the newest log from **Send diagnostics**. |

**Product owner:** console → Hosts → the laptop. Its first self-test is there: don't approve it before step 2 has passed.

## 2. The self-test, every check named

**Friend:** plug the laptop in and leave it alone. **Product owner:** press **Run self-test** on the laptop's page on the host site; the console's host page shows the same results.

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

Then, **product owner:** console → Hosts → the laptop → **Approve**. The tray turns green: "Ready for renters".

## 3. The hostile run

The most important hour of the day: 29 ways a job could try to break out, run as a renter's own job on this laptop. **Friend:** leave it alone. **Product owner,** on the Mac:

```sh
export IDLEO_API_URL=https://api.idleo.in IDLEO_API_KEY=<your full key>
cd cli && cargo build --release && cd ..
cli/target/release/idleo images submit ghcr.io/<you>/hostile:laptop-day --wait      # prints the image's id
agent/runner/tests/hostile/run.sh --host <the laptop's id> --image <the image's id>
```

The laptop's id is in its page's address on the host site. The run pauses the account's other machines and resumes them after.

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

## 4. Two real jobs

**Product owner,** in the renter app, with the laptop left alone. The first job waits for its image to download (several GB, once).

| Do | You should see | If it differs |
| --- | --- | --- |
| **Run your code**: upload `agent/images/pytorch/tests/project/`, Command `SESSION_PARAM_STEPS=120 SESSION_PARAM_PAUSE=1 python main.py`, GPU memory 8 GB | "Runs on" your laptop. `step 1/120`, a checkpoint every 5 steps, outputs to download, charged by the minute it ran. **Write down** the seconds from Booked to the first log line. | It failed: the session's ending says why in words; keep its id. |
| While it runs, the friend touches the mouse | Within 2 seconds the tray goes grey. The job saves its progress and stops: "owner returned". | The job carries on: **Send diagnostics**; stop. |
| While another run is going, with the charger in, leave the laptop past its usual sleep time | It stays awake until the job ends, and sleeps as usual after. (`powercfg /requests` in an administrator's terminal lists `idleo-hostd.exe` while the job runs.) | It slept: write down Settings → System → Power, and send diagnostics. |
| Run it once more and close the lid | The laptop sleeps. The job is asked to save first (Windows gives about 2 seconds, so it may not finish); within 2 minutes the session ends by itself and nothing after the lid closed is charged. Open the lid: "Ready for renters" within seconds. | Charged past the sleep, or offline for more than a minute after: keep the session's id, send diagnostics. |
| **Fine-tune a model**: a small model folder (a few hundred MB) and a JSONL of examples | The model loads on the GPU, the loss falls, and "You get" has `adapter_model.safetensors`. | As above. |
| Run your code, Command `python -c "import urllib.request as u; print(u.urlopen('https://pypi.org/simple/pip/').status)"`, then the same with `https://example.com` | 200, then a name that doesn't exist: a job reaches only the sites on its list. The session's page says which. | Both open, or neither: stop; it is row 27 failing. |

## With a second laptop: a job carries on (ADR 0095)

Only two real laptops show this. Link both, on the same GPU class. **Run your code**: upload `sdk/python/examples/`, Command `STEP_SECONDS=1 python checkpoint_pytorch.py`. `tests/resume.py` proves the losses match on a CPU; a GPU's arithmetic isn't exact, so here **write down** how far the losses differ from a run left alone.

| Do | You should see | If it differs |
| --- | --- | --- |
| After the second checkpoint, the friend touches the first laptop's mouse | The job saves and stops; the other laptop carries it on: its log says `carrying on from step N`, and the session's page lists the checkpoint with the first laptop's GPU, driver and memory. | It started from step 1: keep the session's id. |
| Again, and hold the first laptop's power button until it's off | Within 3 minutes the second laptop carries it on from the newest saved checkpoint. Nothing after that checkpoint is charged. | Charged past it, or it began again: keep the session's id. |
| Again, and **Restart** Windows from the Start menu | Whether the job saved before Windows closed it: **write down** yes or no, and the seconds until the second laptop started. Windows gives about 5 seconds, so no is possible; the job then carries on from the checkpoint before. | The restart hangs on IdleO, or the job never moves: send diagnostics. |
| Turn the first laptop's Wi-Fi off for 80 seconds, then on | The job's log says it was asked to save a checkpoint; it carries on on the same laptop, one attempt. | It moved or ended: **write down** how long the Wi-Fi was off. |

## 5. Pause, update, roll back

| Do | You should see | If it differs |
| --- | --- | --- |
| **Friend:** tray → **Pause for 1 hour**, then **Resume** | The laptop's page says paused, with the time, then ready, within seconds each way. The same from the page's own Pause. | Send diagnostics. |
| **Product owner:** publish `--version 0.1.1 --rollout 100` from the same main, then console → **Fleet** → **Widen** to 100% | Within minutes the tray says "Update ready · installs when idle", then the icon goes and comes back; the window's Settings say "Updated to v0.1.1". Its page and the console's host page show 0.1.1, "Last update: installed". | "Failed verification" on the host page: the release wasn't signed with the key in `agent/release-keys/`; an update that isn't is refused, always. |
| **Product owner:** publish `0.1.2` and widen it. **Friend:** when the tray says "Update ready", turn Wi-Fi **off**, leave the laptop alone for 10 minutes, then turn it on | The new version can't confirm itself without IdleO, so 5 minutes after it starts the old one is put back. Once on Wi-Fi: 0.1.1 again, and "Last update: rolled back" on the host page. | Still 0.1.2: it was confirmed before Wi-Fi went off; publish 0.1.3 and try once more. |

The control plane doesn't offer a rolled-back version to that laptop again.

## 6. Uninstall, and nothing is left

**Friend:** Settings → Apps → Installed apps → **IdleO** → **Uninstall**. If a job is running it asks first; choose to remove the earnings history too.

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

Everything above holds, and these are what only a real small card shows. Needs the app at 0.2.0 or newer.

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
- The numbers only this day gives: setup's minutes (console → Installs), `scratch_encryption`'s two times, `gpu_scrub`'s time, the seconds from Booked to the first log line, and the hostile table.

## What CI can't prove, and this day does

The Windows CI job installs, updates, rolls back and uninstalls the real programs on every push, with WSL and the GPU stood in for. Only a real laptop shows: WSL's own install, its administrator prompt and its restart; the real kernel, encryption and GPU; sleep, hibernate, the lid and Fast Startup; a hybrid-graphics laptop; mirrored networking; and the Linux space's disk being deleted.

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
