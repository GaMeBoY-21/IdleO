# 0103. Changing a price needs a fresh sign-in

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

Changing where payouts go already needed a sign-in in the last 10 minutes, and a new method waits 48 hours (ADR 0040). A listing's price didn't: someone holding a host's open browser could set it to a paisa and rent the laptop, or set it so high it earns nothing.

## Decision

Changing a price that's already set needs a sign-in in the last 10 minutes (`fresh-sign-in-required`), as a payout method does. Setting a first price doesn't. Before the first payout, the host is offered a passkey.

## Alternatives considered

- **A fresh sign-in for every listing change:** the other settings (temperature cap, space kept free) move no money.
- **Requiring a passkey to host:** many hosts' devices can't make one, and the sign-in above covers the risk.

## Consequences

A host who changes a price often signs in again if the last sign-in is more than 10 minutes old. API keys can't set prices at all, as before.
