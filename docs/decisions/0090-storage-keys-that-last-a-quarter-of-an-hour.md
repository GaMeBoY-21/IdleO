# 0090. Storage keys that last a quarter of an hour

- **Status:** Accepted
- **Date:** 2026-12-28

Sources:
- ADRs 0007, 0016, 0017
- Cloudflare R2, temporary access credentials: `ttlSeconds`, minimum 0, maximum 604800, default 900: https://developers.cloudflare.com/api/resources/r2/subresources/temporary_credentials/methods/create/
- AWS STS `AssumeRole`, which MinIO follows: `DurationSeconds` at least 900: https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html

## Context

A laptop gets keys to a session's storage folders and nothing else (ADR 0016). They lasted an hour. They can't be called back: neither R2 nor MinIO revokes one temporary key. So a key copied off a laptop opened the renter's files for up to an hour after the job had ended.

## Decision

1. **Grants last 15 minutes** (`sessions.storage.grant-ttl`), the least MinIO takes and R2's own default. Both accept it, so production and the tests ask for the same.
2. **They're refreshed as before, at half their life** (`CredentialRefreshes`): after seven and a half minutes, by a command that's queued, acked, and minted at delivery.
3. **Never once the attempt has ended.** The queue looks only for attempts that haven't ended. A refresh queued just before the end finds nothing to mint and is withdrawn. A key therefore outlives its job by 15 minutes at most.
4. **Nothing long breaks.** An upload uses whichever grant is current for each part, so one that takes an hour starts under one key and ends under another. If the laptop is away long enough to miss a refresh, its two-minute lease has ended long before.

## How it's proved

- `an_upload_longer_than_its_grant_goes_on_with_the_refreshed_one` (jobcore): a multipart upload outlives its first grant. Its later parts and its end are signed with the second, and the upload is never started again.
- `a_checkpoint_longer_than_its_grant_is_saved_whole_with_the_refreshed_one` (runner): the same for a checkpoint of several files and its marker.
- `StorageGrantScopeTests.anUploadStartedWithOneGrantIsFinishedWithTheNext`: MinIO itself takes an upload started with one key and finished with another.
- `CredentialRefreshTests`: a job that outlives its grants keeps writing checkpoints, and an attempt that ended gets no more keys.

R2 is checked against its documented contract only (`R2GrantIssuerTests`), as before: that it accepts the second key for an upload the first one started is what S3 storage does, and a real account must show it.

## Alternatives considered

- **Five minutes.** R2 would take it and MinIO wouldn't, so what we test and what we run would differ. It would also mean three times the refreshes for ten minutes less.
- **Revoking at the end.** R2 has no such call for one temporary key; rotating the parent key ends every laptop's keys at once.

## Consequences

- Four times as many refreshes: one each 7.5 minutes for a running job, still a few bytes on the stream.
- The first request signed after a grant ends is refused by the agent itself (`StorageError::Expired`), as before.
