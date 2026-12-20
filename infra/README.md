# infra

Production's server and its Cloudflare account, as OpenTofu writes them (ADR 0069): the server and its firewall, at AWS in Mumbai or DigitalOcean in Bangalore as `IDLEO_SERVER_PROVIDER` in `deploy/domain.env` says (ADR 0080); the DNS, HTTPS, WAF, Pages projects and R2 buckets at Cloudflare; and a token for each thing that reads or writes one of those buckets. How production goes online, step by step, is [docs/runbooks/going-online.md](../docs/runbooks/going-online.md).

| File | What it makes |
| --- | --- |
| `server.tf` | Which provider it is, and what the server is told at either: it sets itself up as a hardened k3s server as it first boots (`cloud-init.yaml.tftpl`, `server/`, and k3s's own settings in `deploy/k3s/`) |
| `aws.tf` | At AWS: the network, the fixed address and the EC2 instance, and its serial console kept off |
| `aws-budget.tf` | At AWS: the budgets that email as its free credit is used, and once it costs money |
| `aws-policy.json` | What OpenTofu's IAM user may do there: make and change the server in Mumbai, and delete nothing |
| `digitalocean.tf` | At DigitalOcean: the droplet |
| `firewall.tf` | What reaches it: the web ports from Cloudflare alone, the agents' port from anywhere, and nothing else; the same at both providers |
| `cloudflare.tf` | DNS, HTTPS, redirects, the WAF and the rate rule |
| `pages.tf` | The four sites' projects and addresses |
| `r2.tf` | The buckets, and each one's tokens |

Run it only through `scripts/go-online/tofu.sh`, which pins OpenTofu and reads the keys from the gitignored `private/go-online/keys.env`:

```sh
scripts/go-online/tofu.sh check       # validates, and plans each provider against made-up keys: needs no account
scripts/go-online/tofu.sh plan        # what would change
scripts/go-online/tofu.sh apply       # what scripts/go-online/launch.sh runs
```

- **The domain and the provider** aren't here: they're in `deploy/domain.env`, the one place each is written. Only the chosen provider's resources are made, and only its keys are needed. Changing the provider once production runs is a move (the runbook), which `launch.sh` refuses to do by itself.
- **The state** holds the tokens' values, so it's only ever written encrypted, to `private/go-online/tofu/`. Its passphrase is `STATE_PASSPHRASE` in `private/go-online/made.env`: keep a copy of it, and of the state, in the password manager.
- **The server is never made again by an apply.** A change to what it's given as it's made is ignored once it runs, and destroying it or a bucket is refused. Changing a running server is in the runbook.
- **No secret goes into the server's user data**, which anything on the server can read for as long as it lives.
