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

- Python 3.12 with PyTorch (built for CUDA 12.8), transformers, peft, trl, accelerate, datasets, bitsandbytes, safetensors, numpy, pandas, scikit-learn and the other common libraries. If your folder has a `requirements.txt`, it is installed before your command runs, so add what you need there. Packages come from PyPI over HTTPS.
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

Your logs are what your code prints, standard output and standard error. They show live and stay for 30 days. A line that is only a progress bar is fine.

## Checkpoints, stopping and moving

Your session can stop for reasons you didn't choose: you press Stop, the host's owner comes back to their laptop, the laptop goes offline, or your budget runs out. What happens next depends on which:

- **The laptop was lost** (its owner came back, or it went offline): the same session moves to another GPU, unless you chose to stop. If your job saved a checkpoint, it starts there with it, and you don't pay for minutes after it. **If it saved none, it starts again from the beginning**, and the first try costs nothing.
- **You pressed Stop, or your credit or budget ran out:** the session ends. What's in its outputs folder is saved, as far as there's time. It isn't started again, and a new session starts from the beginning.

This works only for jobs that save checkpoints. Fine-tune does it by itself. Your own code, and your own image, have to do it as below.

To use that:

1. Every few minutes (and at least every `SESSION_CHECKPOINT_INTERVAL` seconds), write a folder `SESSION_CHECKPOINT_DIR/<n>/` with whatever you need to carry on, with `n` going up (1, 2, 3 …). When it is complete, create an empty file `_DONE` inside it. A checkpoint without `_DONE` is ignored, so a crash halfway through writing one never counts.
2. At the start, if `SESSION_RESUME_DIR` is set, load from it instead of starting again. It holds the newest complete checkpoint of the last attempt, as you wrote it.
3. When you are asked to stop, your code gets **SIGTERM** and a short time (about a minute) to finish. Save a last checkpoint, put anything you want to keep in the outputs folder, and exit with 0. A job that ignores it is stopped hard after that time, and loses what it hadn't saved.

A checkpoint counts only once it has been copied to our storage. The folders are kept for 7 days after the session. You can download the last one only if the laptop was lost and you had chosen to stop. A checkpoint can be as large as you need, within the scratch disk, but a very large one takes time to copy, so keep the interval sensible.

[Fine-tune your model](/docs/services/) does all of this for you: it saves on its schedule and on SIGTERM, and resumes by itself.

A small example that does all three (a counting loop that saves every few steps and carries on from where it was):

```python
import json, os, signal, time
from pathlib import Path

out = Path(os.environ["SESSION_OUTPUT_DIR"])
checkpoints = Path(os.environ["SESSION_CHECKPOINT_DIR"])
resume = os.environ.get("SESSION_RESUME_DIR")
step = json.loads((Path(resume) / "state.json").read_text())["step"] if resume else 0
stop = False
signal.signal(signal.SIGTERM, lambda *_: globals().update(stop=True))

def save(n):
    folder = checkpoints / str(n)
    folder.mkdir(parents=True)
    (folder / "state.json").write_text(json.dumps({"step": step}))
    (folder / "_DONE").write_text("")   # last: now it counts

saved = 0
while step < 100:
    step += 1
    time.sleep(1)
    print(f"step {step}", flush=True)
    if step % 10 == 0 or stop:
        saved += 1
        save(saved)
    if stop:
        raise SystemExit(0)
out.mkdir(parents=True, exist_ok=True)
(out / "result.json").write_text(json.dumps({"steps": step}))
```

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
- **Checkpoints are up to your image.** If it doesn't save them, a session that loses its laptop starts again from the beginning. You don't pay for the first try, and you pay for the new one from its start.
- **Downloaded at the start, never charged.** The session shows "Downloading your image · 3.1 of 8.4 GB" first. The download isn't charged and doesn't count against your maximum time. If it doesn't finish within 20 minutes the session ends, uncharged. Bring models and data as inputs rather than baking them in: a smaller image starts sooner.
- **Deleted from the host afterwards.** Your image may hold your code, so it's removed from the host's laptop when the session ends. A run again downloads it again.

If a newer check of our list blocks an image you've already checked, it can't start new sessions, sessions of it that hadn't started are cancelled without charge, and we tell you. Account, My images lists your images, what each check found, and lets you remove one.

## Seeing what happened

`idleo logs <session>` (or the Logs on the session's page) shows the log; `idleo outputs <session> --download <folder>` fetches the outputs. The [command line](/docs/cli/) and the [Python SDK](/docs/sdk/) do the same from your scripts.
