# The server's logs, kept 180 days

India's CERT-In directions (April 2022) ask anyone running a service in India to keep its systems' logs for a rolling 180 days, in India. Production's server is in India at either provider (Mumbai at AWS, Bengaluru at DigitalOcean; ADR 0080), and keeps them there:

| What | Where on the server | Kept |
| --- | --- | --- |
| The system journal: k3s, the kernel and its firewall, SSH, Tailscale, cloud-init | `/var/log/idleo/journal/<day>.log[.gz]` | 180 days |
| Every pod's output: Traefik's access log (each request's time, client address, host, method, router, status, sizes and duration; never the path, a query or a header), the control plane's own lines (ids only), the database's, and the rest | `/var/log/idleo/pods/<day>.log[.gz]`, each line `<namespace>/<pod>/<container> <time> <stream> <flag> <line>` | 180 days |
| The Kubernetes API's audit log (audit-log.md) | `/var/lib/rancher/k3s/server/logs/` | 180 days, by k3s itself |

`idleo-keep-logs.timer` runs `/usr/local/sbin/idleo-keep-logs` (infra/server/keep-logs.py) each minute: it appends what the journal wrote since its last turn (its place is `/var/lib/idleo-logs/journal.cursor`) and each pod log's new lines (kubelet rotates a pod's log at 10 MB and keeps five, so it can't be left to kubelet), to the day's file in UTC; compresses the days before today; and deletes a day more than 180 days old. Everything is root's alone (mode 700). Grafana Cloud keeps its own 14 days of the control plane's logs and metrics, as before; the free plan can't keep 180, and these never leave the server.

The disk: these grow with traffic, and how fast isn't measured yet: `du -sh /var/log/idleo/*` after the first week says, and the capacity check should note it (capacity.md). The `DiskFilling` alert (alerts.md) pages at 80% of the disk, long before they matter. They are never cut short to make room: a full disk is fixed by resizing the droplet's disk or moving old days off by hand to a place in India, never by deleting them.

## Checks

- `systemctl status idleo-keep-logs.timer idleo-keep-logs.service`: the timer is active, and the last run ended `status=0/SUCCESS`. A failed run says which part failed in `journalctl -u idleo-keep-logs`; the next run catches up from where the last one stopped.
- `ls /var/log/idleo/journal /var/log/idleo/pods`: today's file growing, and one `.gz` a day back to 180 days, or to the day the server was made.
- `du -sh /var/log/idleo /var/lib/rancher/k3s/server/logs`: what they take.
- `scripts/go-online/check-server.sh` checks the timer, today's files and the folder's mode.

## Finding something

`zgrep '"ClientHost":"203.0.113.7"' /var/log/idleo/pods/2026-12-1*.log*` finds a client address's requests; `zgrep sshd /var/log/idleo/journal/<day>.log.gz` the SSH sign-ins. What leaves the server for an incident goes only into the incident's private record (breach.md).
