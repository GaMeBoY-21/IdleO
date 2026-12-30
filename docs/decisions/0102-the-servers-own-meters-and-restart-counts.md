# 0102. The server's own figures, and how often containers restart

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

Nothing alerted on the server's processor, memory or network, or on a container restarting again and again. Production is one server (ADR 0036) with one Prometheus, and every pod of ours runs without privilege or a token (ADR 0048).

## Decision

- The control plane reads the server's memory, processor use and TCP retransmissions from its own `/proc` and reports them as meters (`ServerMeters`). A container there sees the whole server's memory and processor, and its own network.
- Restart counts come from kube-state-metrics, told to read pods and nothing else.

## Alternatives considered

- **node_exporter:** the usual answer, but it needs the host's filesystem and namespaces, which our Pod Security level refuses.
- **The kubelet's and cAdvisor's figures:** reached through the API server with a token that can read far more than we need.
- **kube-state-metrics with its default resources:** it would read every object in the cluster, Secrets' names among them.

## Consequences

One more small pod, with a token of its own limited to listing pods. The network figure is the control plane's own, not the server's whole traffic. If the control plane is down, these three go silent, and its own alerts say so.
