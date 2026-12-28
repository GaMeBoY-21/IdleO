---
title: Writing a job
description: What your code sees when {{product}} runs it, and what to leave behind, from inputs and parameters to checkpoints, stopping and failing.
order: 8
path: /docs/writing-a-job/
---

A job is your code, running on someone else's GPU, inside a container. **We provide the GPU. You bring your own model, data and code.** This page is the whole contract between your code and {{product}}, for [Run your Python project](/docs/services/) and for anything you write yourself.

## Who can see your job

{{who-can-see}}

## What your code runs in

- Python 3.12 with PyTorch (built for CUDA 12.8), transformers, peft, trl, accelerate, datasets, bitsandbytes, safetensors, numpy, pandas, scikit-learn and the other common libraries, and `idleo`'s checkpoint helper (see "Checkpoints"). If your folder has a `requirements.txt`, it is installed before your command runs, so add what you need there. Packages come from PyPI over HTTPS.
- You are a normal user, not root. The system is read-only. The one place you can write, other than a 1 GiB `/tmp`, is `/work`, a scratch disk of the size the service shows. Everything in it is deleted when the session ends.
- There is no compiler and no `sudo`. Debuggers (`gdb`, `strace`), `perf`, containers inside your job and `io_uring` don't work either: the sandbox refuses the system calls they need, with "operation not permitted".
- The network is **HTTPS (port 443) and HTTP (port 80) to the sites on your job's list, and nothing else**. You can't reach the host's home network, the host's computer, or other renters. Nothing can connect in to you. There is no IPv6. See "What your job can reach" below.
- One GPU, and the memory you chose. On a laptop, Windows and its screen use part of that memory, which you notice most on a 4 or 6 GB card. A GTX 16 card (they have 4 or 6 GB) can give NaNs in half precision (fp16): use full precision there, or ask for 8 GB. Memory, CPU and process counts have limits; going over memory ends the session with "out of memory".

## Giving your job a token

A private or gated model needs a token. Save it under **Account**, **Secrets**, with a name such as `HF_TOKEN`. Then choose it under **Advanced** when you rent a GPU; from the command line, `--secret HF_TOKEN`; from the SDK, `secrets=["HF_TOKEN"]`.

- **The laptop's owner could read it while your job runs.** The laptop is theirs, and nothing we do changes that. Use a token that can only read, only what this job needs, and revoke it afterwards. Hugging Face's [fine-grained tokens](https://huggingface.co/docs/hub/security-tokens) are made for this. Never use a password or a cloud admin key.
- **Your job reads it from a file,** `/run/secrets/HF_TOKEN`, which is only in memory and gone when the session ends. Turn on "Also as the variable" (`--secret-variable HF_TOKEN`, or `secrets={"HF_TOKEN": "variable"}`) for libraries that look for a variable, as Hugging Face's do. With your own image, that needs a command of your own; an image that runs its own start command gets the file only.
- **We never show it again,** and we hide it in your job's log if your job prints it as it is. We can't hide it once your job has changed it, or written it into its outputs or checkpoints.
- **A token in a parameter or a command is refused** before you rent, because those are kept and shown with the session.

## What your job can reach

Your job reaches a site only by its name, and only if the name is on its list. A name that isn't on it doesn't exist for your job ("Name or service not known"), and an address it never looked up can't be reached at all, so `curl https://1.2.3.4` and DNS over HTTPS fail too. Each lookup that's refused is a line in your session's log.

- **Package and model sites** (the default): PyPI and its file host, Hugging Face and its file servers, GitHub (clones, archives, releases and raw files), PyTorch's and NVIDIA's package servers, and conda's channels. This is enough for `pip install`, `from_pretrained(...)`, `snapshot_download(...)`, `torch.hub` and `git clone` from GitHub.
- **Your links:** the site of every https link you give as an input is added by itself. A link to Hugging Face or GitHub brings their file servers along, where the download is redirected.
- **More sites:** under **Advanced** when you rent a GPU, add up to 10 more, one a line: `data.example.org`, or `*.example.org` for every site one level below `example.org` (not `example.org` itself, and nothing deeper). A wildcard can't cover a whole public suffix such as `*.co.uk` or `*.github.io`, and an address can't be added. From the command line, `--allow-site data.example.org` (repeat it); from the SDK, `internet={"sites": ["data.example.org"]}`.
- **No internet:** choose it under Advanced (`--internet none`, or `internet={"mode": "none"}`) and your job reaches only your links' sites. A template that downloads on its own says what it needs; without it, the download fails.

Links are given by name: an https link to a bare address can't be an input, since your job could never reach it.

## What your code is given

Everything comes as environment variables and folders, so your code reads them like any other setting.

| You get | Where |
| --- | --- |
| A parameter you set in the form | `SESSION_PARAM_<NAME>` (upper case): `SESSION_PARAM_COMMAND`, `SESSION_PARAM_EPOCHS`. Always a string. Never put secrets in a parameter: it is kept, and shown with the session. |
| A secret you chose | The file `/run/secrets/<NAME>`, and the variable `<NAME>` if you asked for one. See "Giving your job a token" below. |
| An input folder or file (upload or link) | The folder `SESSION_INPUT_<NAME>_DIR` (upper case name), read-only, with the paths you uploaded kept. For a service with a `code` input, it is `SESSION_INPUT_CODE_DIR`; the Run-your-code service copies it to `/work/code` and runs your command there. |
| Where to put what you want back | `SESSION_OUTPUT_DIR` (`/work/outputs`). When your code finishes with exit code 0, everything in it is uploaded and listed under the session's outputs. If it fails or is stopped, what's in it by then is uploaded, as far as there's time. |
| Where to save progress | `SESSION_CHECKPOINT_DIR` (`/work/checkpoints`). See below. |
| The progress to carry on from, if this is a later attempt | `SESSION_RESUME_DIR`, unset on a first attempt. |
| How often to save | `SESSION_CHECKPOINT_INTERVAL`, in seconds. |
| Being asked to save now | A file appears at `SESSION_SAVE_NOW_FILE`. See below. |

Your logs are what your code prints, standard output and standard error. They show live and stay for 30 days. A line that is only a progress bar is fine.

## Checkpoints, stopping and moving

A checkpoint is what your job needs to carry on: you save it, and if the laptop is lost, another one starts from it. This section is version 1 of that agreement between your code and {{product}}.

### Three kinds of job

You see which yours is before you rent and on the session's page.

| Kind | What it means | If the laptop is lost |
| --- | --- | --- |
| **Resumable** | It has saved a complete checkpoint, or it is a service that always does (Fine-tune). | It carries on from the newest one, on a similar GPU. |
| **Restartable** | It has none, and you said starting again does no harm (**Start again**, `--restartable`, `restartable=True`). | It starts from the beginning on another GPU. The first try costs nothing. |
| **Not repeatable** | You chose **Never run twice** (`--if-lost stop`, `if_lost="stop"`), for a job that writes somewhere outside. | It ends. It is never started again. |

For your own code or image the answer is **Carry on** unless you change it: it carries on from a checkpoint, and if it has saved none, it ends rather than running twice. You don't pay for that laptop.

What happens between two checkpoints is lost and done again. Nothing is frozen and moved: your program starts afresh and loads what it saved.

### The folder and the markers

1. Write a folder `SESSION_CHECKPOINT_DIR/<n>/` with whatever you need to carry on, `n` going up (1, 2, 3 …). Ordinary files only: links are skipped, and your log says so.
2. When it is complete, create an empty file `_DONE` inside it. A checkpoint without `_DONE` is ignored, so a crash halfway through writing one never counts.
3. We copy it to our storage with a SHA-256 for every file, and mark it `_COMPLETE` last. Only then does it count. Don't use the names `_DONE` and `_COMPLETE` for your own files.
4. On a later try, `SESSION_RESUME_DIR` holds the newest complete checkpoint, as you wrote it. Load from it instead of starting again. It is not set on a first try.

### When to save

- **Every `SESSION_CHECKPOINT_INTERVAL` seconds,** or more often.
- **When the file `SESSION_SAVE_NOW_FILE` appears.** We put it there when we haven't heard from the laptop's app for a while and the job may soon be stopped. It goes away if all is well again. Don't stop, only save.
- **On SIGTERM.** You pressed Stop, the owner wants the laptop back, it is too hot, your credit ran out, or Windows is about to restart or sleep. Save, put what you want to keep in the outputs folder, and exit with 0. You have about a minute, then the job is stopped hard. A restart or a closed lid may not wait that long, so don't count on the last save.

A laptop can also vanish with no warning at all. The interval is what protects you then.

### The helper

The job image has a small helper that does all of this, and works the same outside {{product}}:

```python
from idleo import checkpoint

start = checkpoint.latest()           # None on a first run
step = load(start) if start else 0
for step in range(step, STEPS):
    train()
    if checkpoint.every():            # on the interval, when asked, and on SIGTERM
        write(work, step + 1)         # your own files, into a folder of your own
        checkpoint.save(work, step=step + 1)
    if checkpoint.should_stop():      # you have just saved: leave
        break
```

`load`, `train`, `write` and `work` are yours. Call `checkpoint.every()` or `should_stop()` once inside your loop: from then on SIGTERM asks your job to stop instead of killing it.

For PyTorch, `idleo.torch_checkpoint` saves and restores the model, optimizer, scheduler, gradient scaler, the random states and your place in the data:

```python
from idleo import checkpoint, torch_checkpoint

data = torch_checkpoint.Sampler(len(dataset), seed=1)
loader = DataLoader(dataset, batch_size=32, sampler=data)
step = torch_checkpoint.restore(model, optimizer, scheduler, data=data)   # 0 on a first run
while data.epoch < EPOCHS:
    for batch in loader:
        train(batch)
        step += 1
        data.advance(len(batch))
        if checkpoint.every():
            torch_checkpoint.save(model, optimizer, scheduler, data=data, step=step)
        if checkpoint.should_stop():
            raise SystemExit(0)
    data.next_epoch()
```

It is for one process on one GPU. Complete examples for plain PyTorch, the Hugging Face Trainer and Lightning are in our repository, in `sdk/python/examples`. Each is interrupted and resumed in our own checks and compared with a run that never was. [Fine-tune your model](/docs/services/) does all of this for you.

### Size, and how long it's kept

A checkpoint can be as large as your scratch disk allows. A large one takes time to copy, and until it is copied it doesn't count, so keep it to what you need. We keep every complete checkpoint until 7 days after the session ends. You can download the last one only if the laptop was lost and you had chosen **Never run twice**.

### Moving to another laptop

The next GPU costs the same or less and has at least the GPU memory you asked for, or more if your job used more; a driver that runs your CUDA; and disk for your inputs and the checkpoint. It runs the same image as the first try. If none is free within 10 minutes the session ends, and says why. It also ends after losing 3 laptops.

The session's page shows, for each checkpoint, its size, the GPU, driver and image it was saved on, and what the helper noted (step, CUDA, framework versions).

### What we check, and what we don't promise

- We carry on only from a checkpoint that is complete in storage, with every file there at its size, and the laptop checks each file's SHA-256 before your job starts. A damaged one is dropped, the one before it is used, and your log says so.
- If a job carrying on fails within 10 minutes, before saving anything new, we try once more from the checkpoint before. Then we stop and tell you.
- **We don't check that your checkpoint holds what your code needs.** Test it: stop your job, run it again from the folder.
- **We don't promise the same result** as a run that was never interrupted. Random states and GPU models differ.
- **Work outside the job is not undone.** If your job sent or wrote something between two checkpoints, it may send it again.

## How a job ends

| Your code | The session |
| --- | --- |
| Exits 0 | Completed. All your outputs are uploaded. |
| Exits with an error, or crashes | Ends with "The job stopped with an error", and the last lines of your log. |
| Exits with 2 after writing `/work/idleo-failure.json` = `{"code":"invalid_input","message":"…"}` | Ends with your message, in one plain line, instead of a bare exit code. Use it when what you were given is wrong ("the data file has no `text` field"). It is the only code your file can set. |
| Uses more memory than you chose | Ends with "Ran out of memory". Ask for a larger GPU class, or less memory per step. |
| Fills the scratch disk | Ends with "Ran out of disk space in /work". |
| Runs past its maximum time | Ends with "Reached the longest time you allowed". |

In every row but the first, what's in the outputs folder when your code ends is uploaded too, the smallest files first, for up to 5 minutes. Those minutes are charged. So write results as you go, not only at the end, and write a big file under another name outside the folder first, then move it in: a file your code was still writing is uploaded cut off.

You're charged for the minutes your job ran, in every row here, up to the spending cap you set. A minute counts when both the app on the laptop and our server saw it; that's how time is agreed, not proof of what the GPU worked out. [When a session ends](/docs/when-a-session-ends/) lists what each ending costs and what comes back.

## CUDA on a Windows laptop

The laptops run Windows, and your job runs in Linux on top of it (WSL 2). CUDA works there, with a few limits that NVIDIA lists in its [CUDA on WSL guide](https://docs.nvidia.com/cuda/wsl-user-guide/index.html):

- **Pinned memory is limited.** A job that pins a lot of system memory can fail. In PyTorch, try `pin_memory=False` in your `DataLoader`.
- **No full unified memory.** Code that depends on all of CUDA's managed memory features may not work, or may run slower and use more system memory.
- **The CPU and the GPU can't use managed memory at the same time.** Ask CUDA whether the device supports it (`concurrentManagedAccess`) before relying on it.
- **`nvidia-smi` shows less** than on a Linux machine: GPU use and the list of running programs, for example, may be missing.

Most PyTorch training uses none of these.

## Bring your own image

If your code already lives in a container image with its libraries and CUDA baked in, you can run that image instead of ours: rent a GPU and, under What to run, choose **Use my own image**. You need a verified PAN first (Hosting, Payout details); until then the page says so.

1. **Give its reference**, a tag or a digest: `pytorch/pytorch:2.5.1-cuda12.4-cudnn9-runtime`, `ghcr.io/you/train:v3`, `nvcr.io/nvidia/pytorch:24.10-py3`. From a private registry, give a user name and a **read-only** token that can read only that repository. We keep the token encrypted, use it only to download your image, and delete it after 30 days unused. The host your session runs on receives it for that one download.
2. **We check it** on our server before it can reach anyone's laptop, usually in a few minutes. It must be `linux/amd64`, at most 15 GB compressed and 127 layers. It's blocked if it can't be downloaded or read, or if any program in any layer is on our list of software that isn't allowed (the acceptable use policy). You also see, without being blocked: its known vulnerabilities (with the full list), anything that looks like a secret baked into it ("Your image seems to contain an AWS key in /app/.env. Anyone with this image can read it."), and whether it runs as root.
3. **Rent the GPU**, with a command or without one. A command runs with `/bin/sh -c` in your image's own working directory; left empty, your image's own entrypoint and command run.

What it runs on, and how:

- **The image you checked, exactly.** We resolve your tag to a digest when we check it, and every session runs that digest. Pushing to the tag again changes nothing until you check it again.
- **A host whose driver runs your CUDA.** We read the CUDA version your image needs (`NVIDIA_REQUIRE_CUDA`, else `CUDA_VERSION`) and only offer your session to GPUs whose driver supports it. An image that names no CUDA version runs anywhere.
- **The same sandbox as every job:** user 10001 (not root, whatever your `USER` says), a read-only root file system with a writable `/tmp` and `/work`, no capabilities, and only the sites on its list. Write to `/work` (and your outputs to `$SESSION_OUTPUT_DIR`), not into your image's own folders. Everything under "What your code is given" and "Checkpoints" above holds: `SESSION_*` variables, your files in `/work/input/files/`, checkpoints and outputs.
- **Checkpoints are up to your image.** The helper is three files you can copy into it (`sdk/python/idleo/__init__.py`, `checkpoint.py`, `torch_checkpoint.py`), or follow the folder rules above. If it saves none, a session that loses its laptop ends, unless you chose **Start again**.
- **Downloaded at the start, never charged.** The session shows "Downloading your image · 3.1 of 8.4 GB" first. The download isn't charged and doesn't count against your maximum time. If it doesn't finish within 20 minutes the session ends, uncharged. Bring models and data as inputs rather than baking them in: a smaller image starts sooner.
- **Deleted from the host afterwards.** Your image may hold your code, so it's removed from the host's laptop when the session ends. A run again downloads it again.

If a newer check of our list blocks an image you've already checked, it can't start new sessions, sessions of it that hadn't started are cancelled without charge, and we tell you. Account, My images lists your images, what each check found, and lets you remove one.

## Seeing what happened

`idleo logs <session>` (or the Logs on the session's page) shows the log; `idleo outputs <session> --download <folder>` fetches the outputs. The [command line](/docs/cli/) and the [Python SDK](/docs/sdk/) do the same from your scripts.
