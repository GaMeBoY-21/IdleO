# 0073. A small shared kernel, and where its pieces go

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

The shared kernel (`com.idleo.controlplane`, beside the modules) held 108 classes, more than most modules. Some belonged to one module: Stripe's API, the PDF text of invoices and statements, paydays, the financial year, Razorpay's webhook signature, the tax identity. Nothing stopped the next one from landing there too, because the kernel is the easy place for a type that two modules want.

## Decision

**The kernel holds only what modules share, and says why.** `KernelTests` (ArchUnit) fails when:
- a kernel class depends on any module;
- a kernel class isn't on its list, grouped by why it's shared;
- a listed class is no longer in the kernel.

The groups:
- money;
- ids and clocks;
- API errors and words;
- idempotency and the event registry;
- flags;
- security plumbing;
- personal data;
- what every module gives the console (its lists, work queues and health);
- outside services;
- interfaces one module implements for others;
- the application itself.

**Moved, with no change of behaviour:**
- into `billing`'s API: `StripeApi`, `StripeProperties`, `PdfText`, `PdfStyle`, `Paydays`, `FinancialYear` and `RazorpayWebhookSignature`;
- into `payouts`' API: `TaxIdentity`.

Payouts already depended on billing, so this adds no edge between modules. The kernel is 100 classes (102 after step 1 below).

**Kept, because moving them makes a cycle.** Each of these interfaces is implemented by one module and used by modules that the implementing one depends on:
- `Markets`, `Countries` and `MarketRequirement`: markets implements them, identity uses them, and markets depends on identity.
- `SanctionsScreening` and `PayeeNames`: markets implements them and hosts uses them, while markets reaches hosts through notifications. Moving them into markets made `ModularityTests` find that cycle.
- `AccountProfiles` and the account types, `LegalSettings`, `LegalTexts` and `CudaDrivers`, the same way.

`ControlRoom` and its health source are what every module gives the live dashboard, like `WorkQueue`. They aren't the console's own figures.

## Alternatives considered

- **A module per shared interface** (a `countries` module for `Markets`). A module whose only content is an interface adds a name and no boundary.
- **Moving the interfaces and breaking the cycles with events.** Markets' and sanctions' answers are needed synchronously, in the request that asks.

## Consequences

- A new kernel class is a conscious choice, named in `KernelTests` with its group.
- **Open question: admin governance out of `identity`.** Approvals, admin sessions, roles, step-up and admin passkeys (about 30 classes) are to become a `governance` module. They are woven both ways: identity's audit and access logs read the admin request and approval contexts (17 references from sign-in classes to admin ones), and the admin classes use 23 sign-in ones, passkeys and the security configuration among them. The plan, in order:
  1. Move the audit trail and the request contexts it reads into a module of their own, or the kernel's security plumbing. **Done 2026-12-14, at the product owner's word, before the launch:** `AdminRequestContext` (the request's id, admin session, address and browser) and `ApprovalContext` are the kernel's security plumbing, and `KernelTests` lets only identity say which session or approval an act is under. When the session last gave a factor, which only the step-up check reads, stayed behind as `AdminFactorContext`. The audit and access logs tell the insider-risk signals through identity's `AuditWatch` instead of by name. The trail itself stayed with sign-in: its tables are identity's, and moving `AuditTrail` would change 90 modules' imports and gain no boundary. Identity's sign-in classes no longer name an admin one from the logs; what's left is the listings (step 3), and passkeys, `AdminRecords` and `AdminNoticed`, which move with the admin classes (step 2).
  2. Move the admin classes into `governance`, which depends on `identity`.
  3. Have `identity`'s listings take `governance`'s lists through `AdminListing` rather than by name.

  Each step is behaviour-free and its own commit, run against the admin permission matrix and the step-up tests. Steps 2 and 3 wait until after the pilot's launch: a wrong turn in admin authentication is the worst place to find one.
- **Known limit: tables stay in their schemas.** After the split, `governance` will read and write `identity.admin_*` and `identity.approval_requests`. That is another module's schema, until those tables move to a `governance` schema by expand and contract (ADR 0046):
  1. Create the new tables.
  2. Write both while reading the old.
  3. Read the new.
  4. In a later release, drop the old, with a `-- contract:` line.
