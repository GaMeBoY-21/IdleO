IdleO's command line, `idleo`: rent a GPU by the minute, from your terminal.

## Options for every command

| Argument | What it does |
| --- | --- |
| `--api <URL>` | The API's address. |
| `--json` | Print JSON and nothing else on stdout, for scripts. |

## `idleo login`

Sign in through the web app.

```
idleo login [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `--device-name <NAME>` | What to call this computer in the web app's approval page and in your key's name. |
| `--no-browser` | Print the link, but don't open it. |

## `idleo logout`

Sign out, and revoke this computer's key.

```
idleo logout
```

## `idleo whoami`

Show who's signed in.

```
idleo whoami
```

## `idleo credit`

Your credit: available, on hold, and the history.

```
idleo credit [COMMAND]
```

### `idleo credit history`

Every movement of your credit, newest first.

```
idleo credit history [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `--limit <LIMIT>` | How many entries. Default: 20. |

## `idleo templates`

What you can run, and what each takes.

```
idleo templates [COMMAND]
```

### `idleo templates show`

One template: its inputs, questions and parameters.

```
idleo templates show <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The template's id, from `templates`. |

## `idleo gpus`

The GPUs online now, one laptop a line: its price, speed and reliability, and the id that rents it.

```
idleo gpus [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `--free` | Only the ones free now. |
| `--for <TEMPLATE>` | Only the ones that can run this template (see `templates`). |
| `--model <NAME>` | Only this GPU, like "RTX 4060 Laptop GPU". |
| `--gpu-memory <SIZE>` | At least this much GPU memory, like 12GB. |
| `--max-price <AMOUNT>` | At most this price an hour, in your currency. |
| `--sort <ORDER>` | What comes first: the best match, the lowest price, the fastest, the most speed for the price, the most memory or the most reliable. Default: best. |

## `idleo quote`

What a booking would hold and cost now, without booking it.

```
idleo quote <TEMPLATE> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<TEMPLATE>` | The template to run (see `templates`). |
| `-i, --input <NAME=PATH\|URL\|ID>` | An input, as `name=PATH`, `name=https://…` or `name=ID`, a file you uploaded before (see `files`); repeat it for each input. With one input, `--input PATH` alone. |
| `--param <NAME=VALUE>` | A parameter, as `name=value`. |
| `--preset <QUESTION=OPTION>` | A question's answer, as `question=option`. |
| `--max-spend <AMOUNT>` | The most to spend on this session, in your currency; the template's usual budget if left out. |
| `--max-price <AMOUNT>` | The highest price you'll pay, an hour, in your currency; the best GPU that fits is used if left out. |
| `--gpu <GPU_ID>` | The GPU to rent, by its id from `gpus`: that laptop or none, never another in its place. Left out, we pick the best one free. |
| `--gpu-price <AMOUNT>` | The price an hour you saw for `--gpu`. If it has changed, nothing is booked and you're told the new one. |
| `--if-lost <WHAT>` | If the laptop goes offline: `move`, the default, carries the job on from its last checkpoint on a similar one at the same price or less; `stop` ends there and keeps what was saved, for a job that must never run twice. |
| `--restartable` | The job does no harm run twice: if the laptop goes offline before it saved a checkpoint, start it again from the beginning on another. Without this, such a job ends there. |
| `--gpu-memory <SIZE>` | GPU memory, like 12GB, when the template asks. |
| `--max-runtime <DURATION>` | The longest it may run, like 90m or 2h. |
| `--image <IMAGE_ID>` | Your own image to run, by its id from `images` (for `custom-image`): checked and ready. |
| `--internet <WHAT>` | What the job reaches on the internet: `packages`, the default (the package and model sites, and your links' sites), or `none` (only your links' sites). |
| `--allow-site <NAME>` | One more site the job may reach, as `example.org`, or `*.example.org` for its names one level down; repeat it, up to 10. |
| `--secret <NAME>` | One of your saved secrets the job gets, by its name (save it in the web app: Account, Secrets), as the file /run/secrets/NAME; repeat it, up to 10. The laptop's owner could read it while the job runs. |
| `--secret-variable <NAME>` | The same, and as the variable NAME too, where most libraries look for a token. |

## `idleo run`

Book a GPU for a template, then follow it until it ends.

```
idleo run <TEMPLATE> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<TEMPLATE>` | The template to run (see `templates`). |
| `-i, --input <NAME=PATH\|URL\|ID>` | An input, as `name=PATH`, `name=https://…` or `name=ID`, a file you uploaded before (see `files`); repeat it for each input. With one input, `--input PATH` alone. |
| `--param <NAME=VALUE>` | A parameter, as `name=value`. |
| `--preset <QUESTION=OPTION>` | A question's answer, as `question=option`. |
| `--max-spend <AMOUNT>` | The most to spend on this session, in your currency; the template's usual budget if left out. |
| `--max-price <AMOUNT>` | The highest price you'll pay, an hour, in your currency; the best GPU that fits is used if left out. |
| `--gpu <GPU_ID>` | The GPU to rent, by its id from `gpus`: that laptop or none, never another in its place. Left out, we pick the best one free. |
| `--gpu-price <AMOUNT>` | The price an hour you saw for `--gpu`. If it has changed, nothing is booked and you're told the new one. |
| `--if-lost <WHAT>` | If the laptop goes offline: `move`, the default, carries the job on from its last checkpoint on a similar one at the same price or less; `stop` ends there and keeps what was saved, for a job that must never run twice. |
| `--restartable` | The job does no harm run twice: if the laptop goes offline before it saved a checkpoint, start it again from the beginning on another. Without this, such a job ends there. |
| `--gpu-memory <SIZE>` | GPU memory, like 12GB, when the template asks. |
| `--max-runtime <DURATION>` | The longest it may run, like 90m or 2h. |
| `--image <IMAGE_ID>` | Your own image to run, by its id from `images` (for `custom-image`): checked and ready. |
| `--internet <WHAT>` | What the job reaches on the internet: `packages`, the default (the package and model sites, and your links' sites), or `none` (only your links' sites). |
| `--allow-site <NAME>` | One more site the job may reach, as `example.org`, or `*.example.org` for its names one level down; repeat it, up to 10. |
| `--secret <NAME>` | One of your saved secrets the job gets, by its name (save it in the web app: Account, Secrets), as the file /run/secrets/NAME; repeat it, up to 10. The laptop's owner could read it while the job runs. |
| `--secret-variable <NAME>` | The same, and as the variable NAME too, where most libraries look for a token. |
| `--detach` | Book and print the session's id, without following it. |

## `idleo ls`

Your sessions.

```
idleo ls [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `--all` | Include sessions that have ended. |
| `--state <STATE>` | Only sessions in this state, like running. |
| `--limit <LIMIT>` | How many sessions. Default: 20. |

## `idleo status`

One session: its state, cost so far, and GPU.

```
idleo status <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |

## `idleo logs`

A session's logs.

```
idleo logs <ID> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |
| `-f, --follow` | Keep following until the session has ended. |

## `idleo watch`

Follow a session's state as it changes.

```
idleo watch <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |

## `idleo stop`

Stop a running session.

```
idleo stop <ID> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |
| `--no-checkpoint` | Stop at once, without the minute a job is given to finish what it's doing, and without saving its outputs. |

## `idleo cancel`

Cancel a session that hasn't started.

```
idleo cancel <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |

## `idleo outputs`

A session's outputs, and downloading them.

```
idleo outputs <ID> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |
| `--download <DIR>` | Download the outputs into this folder; a partly downloaded file carries on. |

## `idleo rate`

Rate a session that ended, from 1 to 5 stars.

```
idleo rate <ID> <STARS> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |
| `<STARS>` | How it went, from 1 to 5. |
| `--comment <COMMENT>` | A few words about it, which only we read. |
| `--tag <TAG>` | A quick tag; repeat it for more. Good ones go with 4 or 5 stars, problems with 1 to 3. Left out, the tags it had that still fit are kept. |

## `idleo report`

Report a problem with a session that ended; we look into it and may give credit back.

```
idleo report <ID> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The session's id. |
| `--reason <REASON>` | What went wrong. |
| `--details <DETAILS>` | What happened, in your words. |

## `idleo reports`

Your reports, and what we did about each.

```
idleo reports [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `--limit <LIMIT>` | How many, newest first. Default: 20. |

## `idleo files`

The files you've uploaded, which a session can use again.

```
idleo files [OPTIONS] [COMMAND]
```

| Argument | What it does |
| --- | --- |
| `--limit <LIMIT>` | How many, newest first. Default: 20. |

### `idleo files show`

One upload, and every file in it.

```
idleo files show <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The file's id, from `files`. |

### `idleo files delete`

Delete an upload. Sessions that already used it keep their outputs.

```
idleo files delete <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The file's id, from `files`. |

## `idleo usage`

What you've run and spent this month, day by day.

```
idleo usage
```

## `idleo notifications`

What we've told you: sessions that ended, credit, your account.

```
idleo notifications [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `--limit <LIMIT>` | How many, newest first. Default: 20. |
| `--read` | Mark the ones shown, and everything older, as read. |

## `idleo keys`

Your API keys.

```
idleo keys [COMMAND]
```

### `idleo keys create`

Make a new full key, approved in the web app like a sign-in.

```
idleo keys create [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `--name <NAME>` | What to call it; shown as "CLI on NAME". |

### `idleo keys revoke`

Revoke a key by its id.

```
idleo keys revoke <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The key's id, from `keys`. |

## `idleo images`

Your own container images, and the check each passes before it can run.

```
idleo images [COMMAND]
```

### `idleo images submit`

Check an image so you can run it: a tag or a digest, like `ghcr.io/you/train:v3`. Needs a verified PAN.

```
idleo images submit <REFERENCE> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<REFERENCE>` | The image's reference. |
| `--username <USERNAME>` | A private registry's user name; its read-only token comes from `IDLEO_REGISTRY_TOKEN` or `--token-stdin`. |
| `--token-stdin` | Read the registry's token from standard input instead of `IDLEO_REGISTRY_TOKEN`. |
| `--wait` | Wait for the check, showing its progress, then print what it found. |

### `idleo images show`

One image: its check, what it found, and its warnings.

```
idleo images show <ID> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The image's id, from `images`. |
| `--wait` | Wait until its check is done. |

### `idleo images vulnerabilities`

The known vulnerabilities its check found, most severe first.

```
idleo images vulnerabilities <ID> [OPTIONS]
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The image's id, from `images`. |
| `--limit <LIMIT>` | How many to list; `--json` has them all. Default: 50. |

### `idleo images remove`

Remove an image, and its registry token unless another of your images uses it.

```
idleo images remove <ID>
```

| Argument | What it does |
| --- | --- |
| `<ID>` | The image's id, from `images`. |

## Exit codes

| Code | Meaning |
| --- | --- |
| 0 | Success, or the session completed |
| 1 | The session failed, or the API refused something no other code names |
| 2 | Wrong usage |
| 3 | Not enough credit |
| 4 | No host free |
| 5 | Not signed in |
| 6 | Rate limited |
| 7 | Network |
