# 0062. Security baseline

- **Status:** Accepted
- **Date:** 2026-11-29

## Context

Before real money and real strangers arrive, IdleO needs one statement of how secure it is meant to be, checkable against
the code, so a gap is a known gap and not a surprise. OWASP's Application Security Verification Standard (ASVS 4.0.3) is
the common yardstick: Level 2 for an application holding personal data and payments, Level 3 for the parts where a
failure moves money, hands one person another's control, or reaches into a stranger's home.

The controls already exist across many ADRs: identity and keys (0009, 0024, 0025), the agent channel (0010, 0011, 0032),
the ledger and two witnesses (0005, 0014, 0017), the sandbox (0035, 0038, 0042), admin access (0027, 0051, 0053, 0056),
the cluster (0045 to 0048), personal data (0037) and the four sites (0058). This ADR maps them, and the generated checks
that keep them true, onto ASVS.

## Decision

**IdleO meets ASVS 4.0.3 Level 2 everywhere, and Level 3 for money (billing, payouts, the ledger), admin access
(`/admin/v1`, approvals, masking, audit) and the laptop channel (enrolment, mTLS, leases, the runner).** Every control
below is enforced on the server in one place, and each has a test that fails if it's removed.

| ASVS chapter | Level | Where it's met | The check that keeps it |
|---|---|---|---|
| V1 Architecture, threat model | L2 | Modular monolith with one schema per module (0001); private threat model kept beside the findings; this ADR | ModularityTests, IdentityBoundaryTests |
| V2 Authentication | L2 | No passwords: the provider's sign-in (0009); ID tokens verified per issuer for signature, issuer, audience, expiry, issued-at, auth_time; API keys 256-bit random, stored as SHA-256, shown once, prefixed `idleo_` for secret scanning (0025) | IdTokenVerificationTests, KeyRouteTests |
| V2 Authentication (admin) | L3 | A second factor (TOTP or passkey) for every admin session, a fresh factor for risky actions, five wrong codes lock access (0051) | AdminAccessTests, AdminPermissionMatrixTests |
| V3 Session management | L2 | Stateless bearer tokens; the account's state checked on every request, so suspension cuts access at once; "sign out everywhere" (`POST /v1/me/sign-out-everywhere`, and the admin's `POST /admin/v1/users/{id}/sign-out-everywhere` under `users.suspend`) refuses every token from a sign-in before it, refreshed ones too, since they keep their `auth_time`. The person's call is browser-only, so a key can't sign its owner out, and open to an account still waiting for its invite code, as ending the account is | SuspensionTests, SignOutEverywhereTests, KeyRouteTests, InviteTests |
| V3 Session management (admin) | L3 | The admin session header, held in memory only, bound to the sign-in identity, 30 minutes idle, 8 hours absolute, ended from the console | AdminAccessTests |
| V4 Access control | L2/L3 | Deny by default; owner taken from the token, never the body; another person's thing is the same 404 as one that doesn't exist; rules decided on the route Spring reached, never the path's spelling; 57 permissions in 6 roles; approvals not self-approvable | **AccessMatrixTests** (every operation in the contract), AdminPermissionMatrixTests, AdminPathSpellingTests, ImageCheckTests (internal paths) |
| V5 Validation, sanitisation, encoding | L2 | Bean Validation on every request record; one problem catalog; JSON text refuses NUL and half surrogate pairs (`RequestText`); parameterised SQL only; React's escaping, one `dangerouslySetInnerHTML` on build-time Markdown | RequestTextTests, MalformedQueryTests, ProblemCatalogTests, Semgrep |
| V6 Cryptography | L2 | PAN, UPI and registry tokens sealed with keys outside the database (`Sealer`); TOTP secrets sealed; random from `SecureRandom`; Ed25519 release signatures (0034) | PanTests, TotpTests, the release verification tests |
| V7 Errors and logging | L2 | No stack trace, version or SQL in any answer; structured logs with personal data masked; security log of sign-ins and admin codes; hash-chained audit log with off-site copies | ProblemDetailsTests, LoggingTests, AuditChainTests |
| V8 Data protection | L2 | Data minimised and retained by rule (0037); masking on every admin response; reveal logged and alerted | PersonalDataMaskTests, PersonalDataMapTests |
| V9 Communications | L2 | TLS everywhere; HSTS with subdomains and preload on every deployed site; mTLS for agents | headers.test.ts, AgentGatewayTests |
| V10 Malicious code | L2 | Actions pinned by SHA, lock files, a week's cooldown before a new release is proposed, CodeQL, gitleaks, Trivy, cargo-deny, zizmor | the `workflows`, `images` and `deny` checks |
| V11 Business logic | L3 | Double-entry ledger, append-only, posted only through `Ledger.post` by transaction id; two witnesses for every billed minute; per-renter locks on booking; webhooks verified, stored once and re-fetched | LedgerWriterBoundaryTests, CreditCommandProcessTests, payment and payout tests |
| V12 Files and resources | L2 | Uploads straight to storage with presigned URLs scoped to one object; renters' images checked before a host sees them (0042); internal and metrics ports never reachable from the public one | UploadApiTests, UploadNamesTests, ImageCheckTests, MetricsPortTests |
| V13 API | L2 | One OpenAPI contract, generated and checked; Idempotency-Key on every create; rate limits per person and address with Retry-After; CORS to the four origins only, no credentials | ApiContractTests, AccessMatrixTests |
| V14 Configuration | L2 | `ProductionSettingsGuard` refuses development settings; Pod Security "restricted", deny-by-default network, signed and pinned images (0048); CSP with hashes only | ProductionSettingsGuardTests, the `security` suite, kyverno test |
| Laptop channel (V1, V4, V9, V11) | L3 | mTLS with certificates bound to one host and checked per stream; leases on the server's clock; the sandbox: non-root, read-only, no capabilities, LAN blocked, encrypted scratch | AgentGatewayTests, the 16 hostile tests |

**Not applicable:** V2.4 password storage (Firebase keeps them; V2.1's length and common-password rules are ADR 0084's); V3.4 cookie attributes and V4.2.2 CSRF tokens (no
cookie carries a session: the API takes only bearer tokens, the admin session a header); V12.6 SSRF from server-side URL
fetching (the control plane fetches no URL a person names: renters' images are pulled by the scanner in its own pod,
and input links by the job inside its sandbox).

**Open, and tracked in the findings:** refusing unknown JSON fields (V5.1.4) is left off on purpose so an older CLI or SDK keeps working, since every
body binds to a record and can't set a field it doesn't declare; a CSP report endpoint and Trusted Types on the admin site
(V14.4).

## Alternatives considered

- **ASVS Level 3 everywhere.** Level 3's extra controls (for example, hardware-backed keys for every user) cost more than
  the risk they remove outside money, admin and the laptop channel.
- **No standard, our own list.** Easier to write, but nobody outside could check it, and an outside pentest has nothing
  to test against.

## Consequences

- A new endpoint is covered by AccessMatrixTests the day it lands, and fails it until someone says whose its thing is.
- A gap in the table above is a finding, fixed or explained, never silent.
- The outside pentest (docs/security/pentest-brief.md) tests against this table.
