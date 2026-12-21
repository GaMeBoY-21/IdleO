# Personal data map

Every place IdleO keeps something about a person: what it is, why we keep it, how long, and what happens to it when the person deletes their account. Every change that stores something new about a person updates this page in the same commit. `PersonalDataMapTests` fails when a database table or column, or a storage key prefix, exists that this page doesn't list, and when a retention rule named here has no job (or a job no line here).

How to read it:

- **Personal** columns are in bold: they name, describe or can reach a person (an email, a name, a file name, free text a person or an admin wrote, an address, a hardware id). A plain id (a UUIDv7) is pseudonymous: it points at a person only through `identity.users`, which erasure empties.
- **Whose** finds one person's rows (`:user` their id, `:sessions` the sessions they booked, `:hosts` their machines, `:uploads` their uploads, `:installs` their machines' setup installs, `:address_hash` their address's SHA-256); `PersonalDataMapTests` runs it for two people, before and after an export and an erasure.
- **Export** is where those rows are in "Download my data" (`account.json`'s `apiKeys` is `account: apiKeys`), or `—` when they say nothing about the person that another file doesn't already (a hold, a minute's witnesses) or are only security material (hashed codes, sealed secrets).
- **Kept** names the retention rule that deletes it (written `rule:` and its name, one job each, see "Retention rules" at the end), or says what keeps it.
- **On erasure** starts with what the erasure job (ADR 0037) does, which the test checks: *Deleted* (no row of theirs is left), *Cleared* (rows may stay, keyed by the opaque id, with every personal column empty: null, `''` or `{}`), or *Kept* (nothing personal in it beyond the opaque id, or kept for a reason the line gives).
- Periods marked LEGAL(confirm) are a lawyer's to confirm; they are set in one place, the `legal:` block of `control-plane/src/main/resources/application.yaml`.

## The database (PostgreSQL)

One schema per module. Backups hold the same data for 30 days (see "Backups").

### identity

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `console.notes` | id, subject_kind, subject_id, subject_user_id, author_id, **body**, pinned, open_investigation, created_at, edited_at, version | `subject_user_id = :user` | account: staffNotes | Notes by staff about a person, or their host, session or payment (ADR 0052), and a person's nominee under section 14 of the DPDP Act, pinned: the nominee's **name** and **email** (docs/runbooks/alerts.md, Privacy request due). In their export, LEGAL(confirm), except one written for a fraud investigation while it's open, LEGAL(confirm) | Until they go, or the record does | Deleted |
| `console.tags` | id, label, colour, created_at | — | — | The Owner's vocabulary of tags (ADR 0052) | Kept: no person | Kept: no person |
| `console.saved_views` | id, owner_id, list_name, name, shared, **query**, created_at | `owner_id = :user` | — | An admin's saved views of a list (ADR 0052): the query is the list's filters, which an admin can type a name into. Not about the person who saved them, so not in their export | Until they delete it, or they go | Deleted |
| `console.rollups` | part, body, took_ms, computed_at | — | — | The live dashboard's rollups (ADR 0056): counts, sums and figures by GPU model, about no one person | Replaced each turn | Kept: no person |
| `console.table_settings` | admin_id, table_key, settings, updated_at | `admin_id = :user` | — | How an admin likes each console table: column order, widths, pins and density (ADR 0057) | While they're an admin | Deleted |
| `console.tag_assignments` | subject_kind, subject_id, tag_id, subject_user_id, added_by, added_at | `subject_user_id = :user` | account: staffTags | Which tag is on what (ADR 0052). In their export, LEGAL(confirm) | Until they go | Deleted |
| `identity.users` | id, status, **email**, email_verified, **display_name**, created_at, updated_at, version, suspension_cause, **email_canonical**, tokens_valid_after, country, currency, language, time_zone, country_said_at, sign_up_country, **phone_number**, ways_in, ways_in_seen_at, number_check, number_check_since, **username**, username_chosen_at | `id = :user` | account: account | The account: who to write to and what to call them; the phone number the sign-in provider proved by SMS (ADR 0068), in E.164, to sign in with, to find the account in the console (masked to its last 2 digits) and to keep one account a number; the username others see the account by (ADR 0077), and when it was chosen, so a change waits 30 days | The account's life | Cleared: email, name, number and username, status `erased`; the row stays as a tombstone, so the ids money records keep resolve to "an erased account" and to nobody |
| `identity.usernames` | **name**, user_id, claimed_at, released_at, released_because | `user_id = :user` | account: usernames | Every username ever held (ADR 0077): the one the account holds now, and each it renamed away from or Trust & Safety reset, so none is ever given to anyone else and nobody can pass for someone who renamed or left; the console shows a person's history | For good: a name is never reused | Deleted: the link to them (`user_id` cleared); each name stays retired, tied to no one |
| `identity.external_identities` | id, user_id, **issuer**, **subject**, created_at, last_sign_in_at, signed_in_at | `user_id = :user` | account: signInIdentities | Which sign-in provider account is this person; `signed_in_at` is the newest token's `auth_time` | The account's life | Deleted |
| `identity.api_keys` | id, user_id, **name**, scope, key_hash, display_prefix, created_via, created_at, last_used_at, revoked_at | `user_id = :user` | account: apiKeys | The CLI's and scripts' keys (ADR 0025); the name is the person's label | The account's life (revoked keys too, so a leaked one stays recognisable) | Deleted (revoked first, in the first step) |
| `identity.cli_logins` | id, user_code_hash, poll_token_hash, **device_name**, created_at, expires_at, approved_by, approved_at, redeemed_at, api_key_id | `approved_by = :user` | account: deviceSignIns | A device sign-in in progress (10 minutes) | `rule: cli-logins` | Deleted |
| `identity.invite_codes` | id, code_hash, **note**, created_by, created_at, expires_at, used_by, used_at, unlocks | `used_by = :user` | account: inviteCode | Access by invitation (ADR 0024); the note is the admin's label for whom | Unused: `rule: invite-codes`; used: the account's life | Cleared: the note of the code they used; codes they made as an admin stay, by id |
| `identity.activation_attempts` | id, user_id, attempted_at | `user_id = :user` | — | 5 invite tries an hour | `rule: activation-attempts` | Deleted |
| `identity.user_sides` | user_id, side, unlocked_at, code_id | `user_id = :user` | account: sidesUnlocked | Which sides of the account (renting, hosting) a code unlocked (ADR 0058) | The account's life | Deleted |
| `identity.admins` | user_id, granted_by, granted_at, totp_secret, totp_confirmed_at, last_totp_step, locked_at, version | `user_id = :user` | — | Who may use the admin console (ADR 0027); the TOTP secret is sealed | While an admin | Deleted (the role is revoked first) |
| `identity.admin_roles` | id, name | — | — | The console's roles (ADR 0051): no person | Kept | Kept: no person |
| `identity.admin_role_permissions` | role_id, permission | — | — | What each role may do (ADR 0051): no person | Kept | Kept: no person |
| `identity.admin_role_grants` | user_id, role_id, granted_by, granted_at | `user_id = :user` | — | Which roles an admin holds (ADR 0051) | While an admin | Deleted |
| `identity.admin_sessions` | id, user_id, identity_id, token_hash, created_at, expires_at, ends_by, ended_at, factor_at, last_used_at, **ip**, **user_agent**, ended_by | `user_id = :user` | — | An admin console session: its start, last use, address and browser (ADR 0051), for the admin and an Owner to read, masked | `rule: admin-sessions` | Deleted |
| `identity.admin_passkeys` | id, user_id, **name**, credential_id, public_key, signature_count, uv_initialized, backup_eligible, backup_state, transports, attestation_object, client_data_json, created_at, last_used_at | `user_id = :user` | — | An admin's passkeys (ADR 0051): the public key and the name they gave it | While an admin | Deleted (the role is revoked first) |
| `identity.admin_passkey_challenges` | id, user_id, kind, challenge, expires_at, used_at | `user_id = :user` | — | A passkey challenge, used once, for five minutes | While an admin | Deleted (the role is revoked first) |
| `identity.admin_recovery_codes` | id, user_id, code_hash, created_at, used_at | `user_id = :user` | — | The admin's one-time codes, hashed | While an admin | Deleted |
| `identity.user_passkeys` | id, user_id, **name**, credential_id, public_key, signature_count, uv_initialized, backup_eligible, backup_state, transports, attestation_object, client_data_json, created_at, last_used_at | `user_id = :user` | account: passkeys | A person's passkeys (ADR 0068), a faster fresh sign-in: the public key and the name they gave it | Until they remove it | Deleted |
| `identity.user_passkey_challenges` | id, user_id, kind, challenge, expires_at, used_at | `user_id = :user` | — | A passkey challenge, used once, for five minutes | `rule: passkey-challenges` | Deleted |
| `identity.passkey_proofs` | user_id, signed_in_at, proved_at | `user_id = :user` | — | A passkey tap that made a sign-in fresh, for ten minutes (ADR 0068) | `rule: passkey-proofs` | Deleted |
| `identity.way_in_permits` | user_id, way, until | `user_id = :user` | — | Leave to remove or change a way in, for five minutes after a fresh sign-in (ADR 0068) | `rule: way-in-permits` | Deleted |
| `identity.phone_code_requests` | id, asked_at, number_hash, device_hash, address_hash, country | — | — | Each SMS sign-in code asked for through the app, for the limits per number, device and address and the day's cap (ADR 0068): keyed hashes (HMAC under the invite-code key), never the number or the address | `rule: phone-code-requests` | Kept for two days: keyed hashes no one can tie to a person without the key and the number |
| `identity.admin_code_attempts` | id, user_id, succeeded, attempted_at | `user_id = :user` | — | Locks the console after 5 wrong codes in 15 minutes | `rule: admin-code-attempts` | Deleted |
| `identity.idempotency_keys` | user_id, idempotency_key, request_hash, state, response_status, response_location, **response_body**, locked_at, created_at, expires_at | `user_id = :user` | — | Repeating a create request returns the same answer | `rule: idempotency-keys` | Deleted |
| `identity.security_events` | id, user_id, kind, detail, **address**, at, **device**, **device_family** | `user_id = :user` | account: securityLog | The security log (ADR 0037): sign-ins, refused and failed sign-ins, API key and device sign-in events, admin console sign-ins and wrong codes, email changes, export and deletion requests. The only place an IP address is kept; shown only in the admin console. `device` and `device_family` are hashes of the browser's name, with and without its version numbers: the first finds the same device (ADR 0052), the second says whether a sign-in is from a new one (ADR 0026) | `rule: security-events`, `legal.retention.security-events` (a year, LEGAL(confirm)) | Kept: the opaque id, the kind and the address, until the rule deletes it |
| `identity.notice_acceptances` | id, user_id, terms_version, privacy_version, age_confirmed, accepted_at | `user_id = :user` | account: noticesAccepted | Which Terms and privacy notice the person accepted, and that they confirmed their age (ADR 0037) | `legal.retention.money-records`, LEGAL(confirm) | Kept: ids only, the record of what was agreed |
| `identity.approval_requests` | id, kind, permission, target_type, target_id, target_version, **params**, **changes**, requested_by, requested_session, **reason**, state, solo, run_after, decided_by, **decision_reason**, decided_at, failure, download_kind, downloaded_at, expires_at, created_at, finished_at, version | — | — | Maker-checker requests (ADR 0051): the exact action, its parameters and who asked, by ids; an admin's free-text reasons | Kept with the audit log it explains (`legal.retention.audit-log`, 8 years, LEGAL(confirm)); not deleted yet | Kept: ids and admins' words |
| `identity.personal_data_access` | id, admin_id, subject_user_id, field, record_id, **reason**, admin_session_id, at | `subject_user_id = :user` | account: staffAccess | The access log (ADR 0051): who at IdleO viewed or revealed whose data, which field (`invoice_pdf` for a downloaded invoice, whole; `search` for a search of the console, its text masked and no person named; `export` for a list's file, no person named), why and when. In the person's export, by the admin's id, LEGAL(confirm) | `rule: personal-data-access`, `legal.retention.security-events` (a year, LEGAL(confirm)) | Deleted; the audit log keeps each reveal by id |
| `identity.audit_log` | id, actor_kind, actor_user_id, actor_name, action, target_type, target_id, **reason**, before, after, created_at, seq, prev_hash, hash, request_id, admin_session_id, **ip**, **user_agent**, approval_id | — | — | Every privileged action (ADR 0027), append-only by trigger and hash-chained (ADR 0051). Its entries hold ids only, no email or name (`AuditLog` refuses an entry with an email or an address in it; a test reads every row). The ip and user_agent columns are where the act came from: the admin's or owner's own, masked in the console | `legal.retention.audit-log`, 8 years, LEGAL(confirm); not deleted yet (ADR 0037) | Kept: ids only. The erasure itself is audited by id |
| `identity.audit_chain_head` | one, seq, hash | — | — | The newest row's place and hash | As the log | Kept: no person |
| `identity.audit_chain_checks` | id, trigger, rows_read, head_seq, intact, broken_seq, detail, took_ms, checked_at | — | — | Each check of the chain (ADR 0051) | As the log | Kept: no person |
| `identity.audit_offsite_copies` | day, rows_held, first_seq, last_seq, head_hash, object_key, sha256, written_at | — | — | Which day's rows went off site (ADR 0051) | As the log | Kept: no person |
| `flags.flags` | key, paused, until, resume_automatically, **reason**, changed_by, changed_at, version | — | — | The kill switches and maintenance mode (ADR 0056): each flag's state and its last change, by the admin's id, with their free-text reason. Not about the person who changed it, so not in their export | As long as the flag exists; the history is the audit log | Kept: an admin's id and words |
| `markets.markets` | country, renting, hosting, currency, payment_provider, payout_provider, tax_rules, language, legal_texts, changed_at, version, calling_code | — | — | How IdleO works in each country (ADR 0066): nobody in it | As long as the country exists; the history is the audit log | Kept: no person in it |
| `markets.waitlist` | id, country, side, **email**, token_hash, created_at | — | — | Someone in a country that isn't open, who asked to be told when it is (ADR 0066). It isn't tied to an account, and is used for one email | Until that email is sent, or they take it back with the link they were given | Kept: it isn't an account's |
| `markets.sanctions_imports` | list, entries, sha256, imported_at | — | — | Which edition of each sanctions list is in use: nobody in it | Replaced each day | Kept: no person in it |
| `markets.sanctions_names` | list, entry_ref, **name**, key, kind | — | — | The public OFAC, UN and EU sanctions lists, as published: names of people who aren't ours, needed to screen who we pay (ADR 0066) | Replaced whole each day | Kept: it isn't an account's |
| `markets.sanctions_matches` | id, user_id, list, entry_ref, **listed_name**, **name_key**, state, found_at, decided_at, decided_by, **reason**, version | `user_id = :user` | account: sanctionsScreening | A name of theirs is on a sanctions list, and what an admin decided (ADR 0066). The admin's words aren't in the export | The account's life; a confirmed one as long as the money records it explains | Deleted, unless it was confirmed: the law has us keep that |

### hosts

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `hosts.hosts` | id, owner_user_id, **name**, status, created_at, updated_at, version, os, agent_version, last_seen_at, gpu_temp_cap_c, paused_at, paused_until, keep_free_gb, removed_at, blocklist_version, country, test_renter_id | `owner_user_id = :user` | hosting: machines | A machine and its owner (ADR 0023); the name is the owner's; `test_renter_id` is ours, on the smoke test's machine alone (ADR 0069) | Removed hosts stay: the ledger points at them | Cleared: removed as "Remove" does, the name emptied; the row stays, because the ledger points at it |
| `hosts.agent_rollouts` | release, percent, paused, **reason**, changed_by, changed_at, created_at, version | — | — | Each release's staged rollout (ADR 0056): its share of hosts, and its last change by the admin's id with their reason. Not about anyone's machine | As long as the release is listed | Kept: an admin's id and words |
| `hosts.host_gpus` | host_id, **gpu_uuid**, model, vram_mb, driver_version, cuda_driver_version, compute_capability, first_seen_at, last_reported_at, gone_at | `host_id in (:hosts)` | hosting: gpus | What the scheduler offers; the GPU's uuid is a hardware id | With the host | Deleted |
| `hosts.host_certificates` | serial, host_id, fingerprint_sha256, not_before, not_after, revoked_at, created_at | `host_id in (:hosts)` | — | The agent's mutual-TLS certificates | With the host | Kept: revoked (no personal data) |
| `hosts.enrolment_codes` | host_id, code_hash, expires_at, created_at, used_at | `host_id in (:hosts)` | — | An operator's enrolment code, hashed | With the host | Deleted |
| `hosts.price_listings` | host_id, workload_type, price_paise_per_min, created_at, updated_at, price_per_hour, currency | `host_id in (:hosts)` | hosting: prices | The owner's price | With the host | Kept (no personal data) |
| `hosts.status_changes` | id, host_id, from_status, to_status, **reason**, changed_by, created_at | `host_id in (:hosts)` | hosting: history | A host's history: activated, suspended, removed | With the host | Kept; `changed_by` names an admin by id |
| `hosts.self_tests` | host_id, passed, distro_version, agent_version, checks, reported_at, upload_kbps, upload_cap_kbps, download_kbps, other_linux_apps | `host_id in (:hosts)` | — | The agent's last self-test | With the host | Deleted |
| `hosts.update_results` | host_id, version, outcome, detail, reported_at | `host_id in (:hosts)` | — | How the last update went (ADR 0034) | With the host | Deleted |
| `hosts.self_test_results` | id, host_id, passed, reported_at | `host_id in (:hosts)` | — | Whether each self-test passed, for the host score's pass rate over the last 30 days | `rule: self-test-results` | Deleted |
| `hosts.host_scores` | host_id, reliability, bandwidth, session_score, self_test_score, penalty, rating_score, sessions_finished, sessions_lost, self_tests_passed, self_tests_failed, reports_upheld, flags, speed_kbps, computed_at | `host_id in (:hosts)` | — | The host score the scheduler ranks by: counts and averages, no renter | With the host | Deleted |
| `hosts.host_score_history` | host_id, day, reliability, bandwidth, penalty | `host_id in (:hosts)` | — | The last figures of each day, for the host's page in the console (ADR 0052): no renter | 180 days, and with the host | Deleted |
| `hosts.self_test_runs` | id, host_id, requested_by_kind, requested_by, requested_at, state, checks, refused, finished_at | `host_id in (:hosts)` | — | Each self-test asked for in the web app, by the owner or an admin, with the checks that came back; the 6 a day limit reads it | `rule: self-test-runs` | Deleted |
| `hosts.host_links` | id, poll_token_hash, **machine_name**, os, agent_version, **gpus**, created_at, expires_at, approved_by, approved_at, host_id, denied_by, denied_at, redeemed_at, install_id | `approved_by = :user or denied_by = :user` | hosting: links | Linking a machine by approval (ADR 0032); the machine's name is Windows' computer name | `rule: host-links` | Deleted |
| `hosts.install_events` | id, install_id, step, outcome, reason, duration_ms, at, setup_version, windows_build, gpu_model, received_at, detail | `install_id in (:installs)` | — | How setup went (ADR 0033): nothing naming the person or machine, `detail` scrubbed by setup | `rule: install-events` | Deleted: those of their machines' links |
| `hosts.idempotency_keys` | user_id, idempotency_key, request_hash, state, response_status, response_location, **response_body**, locked_at, created_at, expires_at | `user_id = :user` | — | As identity's | `rule: idempotency-keys` | Deleted |

### agentgateway, scheduling

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `agentgateway.agent_commands` | id, host_id, session_id, type, **payload**, message_id, requires_ack, status, attempts, expires_at, created_at, sent_at, acked_at | `session_id in (:sessions)` | — | Every message to an agent; a StartSession carries the renter's parameters and input links | `rule: agent-commands` | Deleted: their sessions' commands |
| `agentgateway.presence_changes` | id, host_id, state, at | `host_id in (select id from hosts.hosts where owner_user_id = :user)` | hosting: presenceChanges | When each of their machines came online, went offline or couldn't be seen (ADR 0056): the host page's history, utilisation and reconnects. Never an address | `rule: presence-changes` | Deleted |
| `agentgateway.presence_states` | host_id, state, since | `host_id in (select id from hosts.hosts where owner_user_id = :user)` | — | Each machine's last recorded presence, what a change is checked against | While the machine exists | Deleted |
| `scheduling.offers` | id, session_id, host_id, attempt_number, status, decline_reason, expires_at, created_at, answered_at, session_attempt, **gpu_uuid** | `host_id in (:hosts)` | — | Which host was offered a session | `rule: offers` | Cleared: the GPU's uuid of the owner's machines; the offers stay, ids only |

### sessions

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `sessions.sessions` | id, renter_id, host_id, type, state, attempt, template_id, image_digest, vram_needed_mb, max_price_paise_per_min, price_paise_per_min, max_spend_paise, max_runtime_seconds, lease_expires_at, idempotency_key, request_hash, state_changed_at, version, created_at, started_at, error_code, **params**, **presets**, checkpoints_deleted_at, files_deleted_at, image_id, outputs_notice_at, currency, max_price_per_hour, price_per_hour, host_price_per_hour, host_currency, fx_quote_id, hosts_in, renter_country, host_free_at_booking, internet, **internet_sites** | `renter_id = :user` | sessions: sessions | A session: what ran, on which host, at what price; the parameters and the sites the renter let its job reach (ADR 0081) are the renter's | A money record: `legal.retention.money-records` | Cleared: parameters and presets emptied, the sites the renter added removed, the request's key and hash replaced; kept as a money record |
| `sessions.attempts` | session_id, attempt, host_id, **gpu_uuids**, command_id, minute_index_base, resume_from_attempt, resume_from_seq, start_delivered_at, created_at, running_at, ended_at, price_paise_per_min, stop_requested_at, stop_reason, stop_deadline, grants_minted_at, refresh_queued_at, latest_log_seq, lost_reason, image_done_bytes, image_total_bytes, currency, price_per_hour, host_price_per_hour, host_currency, fx_quote_id | `session_id in (:sessions)` | — | Each attempt's host and times, the basis of a charge | A money record | Kept: no personal data but the GPUs' uuids, emptied when their machines' owner is erased |
| `sessions.session_events` | id, session_id, from_state, to_state, reason, at | `session_id in (:sessions)` | sessions: timeline | The session's timeline | A money record | Kept |
| `sessions.unmet_bookings` | session_id, gpu_class_mb, asked_hour, why, asked_at, ended_at | `session_id in (:sessions)` | — | A booking that ended without a host, for the control room's demand heatmap (ADR 0056): no person, only the session | A money record, with the session | Kept: it names no one |
| `sessions.lease_coverage` | id, session_id, attempt, covered_from, covered_until | `session_id in (:sessions)` | — | The control plane's witness of each minute (ADR 0017) | A money record | Kept |
| `sessions.checkpoints` | id, session_id, attempt, object_key, step, created_at, completed_at | `session_id in (:sessions)` | files: sessionFiles | Where a checkpoint is | With its objects: `rule: checkpoints` | Deleted with the objects |
| `sessions.session_inputs` | session_id, **name**, upload_id, **url** | `session_id in (:sessions)` | sessions: inputs | What a session took as input (ADR 0022) | With the session | Deleted |
| `sessions.uploads` | id, user_id, **name**, size_bytes, part_size_bytes, status, idempotency_key, request_hash, created_at, completed_at, expires_at, version, file_count, last_used_at | `user_id = :user` | files: uploads | My files | `rule: uploads` (30 days after a session last used it; unfinished, a day) | Deleted, with its objects |
| `sessions.appeal_uploads` | upload_id, user_id, created_at | `user_id = :user` | — | Which of a person's uploads are for an appeal (ADR 0053): the one kind a suspended account may make, at most 3 in 30 days | With its upload | Deleted, with the upload |
| `sessions.storage_operations` | day, class_a | — | — | What a local stack has used of a real bucket's free plan; empty in production | Always | Kept (no personal data) |
| `sessions.storage_listings` | only_one, other_bytes, listed_at | — | — | The same: the bucket's last listing | Always | Kept (no personal data) |
| `sessions.upload_files` | upload_id, **path**, stored_path, size_bytes, object_key, multipart_id, completed_at | `upload_id in (:uploads)` | files: uploads | Each file of an upload | With the upload | Deleted |

### metering, billing (money records)

Money records are kept for `legal.retention.money-records` (8 years, LEGAL(confirm)) and keyed by opaque ids. Nothing personal is in them beyond who (an id) and how much. The ledger is append-only by trigger; deleting money records after the period is a later decision (ADR 0037).

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `metering.metered_sessions` | session_id, renter_id, started_at, max_spend_paise, ended_at, closed_at, created_at, settlements, next_window_at, low_credit, stopped_for, turn_at, currency, paid_ahead | `renter_id = :user` | — | Metering's view of a session | Money record | Kept |
| `metering.metered_attempts` | session_id, attempt, checked_through | `session_id in (:sessions)` | — | | Money record | Kept |
| `metering.usage_minutes` | session_id, minute_index, minute_at, agent_reported, agent_attempt, gpu_seconds, avg_util_pct, lease_alive, lease_checked, lease_attempt, billed, waived, settlement_txn, refund_txn | `session_id in (:sessions)` | — | Each minute's two witnesses (ADR 0017), partitioned by month | Money record | Kept |
| `metering.settlements` | txn_id, session_id, window_number, window_end, minutes, amount_paise, host_share_paise, commission_paise, settled_at, currency, fx_margin_paise | `session_id in (:sessions)` | — | Each 15-minute settlement | Money record | Kept |
| `metering.settlement_parts` | txn_id, host_id, amount_paise, host_share_paise, minutes, host_earned, host_currency, fx_margin_paise, fx_quote_id, carried | `host_id in (:hosts)` | — | | Money record | Kept |
| `metering.waivers` | session_id, attempt, host_id, checkpoint_at, waived_from, waived_from_minute, refund_txn, refunded_minutes, refunded_paise, host_refund_paise, platform_refund_paise, created_at | `session_id in (:sessions)` | — | Lost-attempt waivers | Money record | Kept |
| `metering.review_minutes` | session_id, minute_index, minute_at, attempt, reason, created_at, resolution, **resolution_reason**, resolved_by, resolved_at, settlement_txn, version | `session_id in (:sessions)` | — | Minutes one witness saw (ADR 0027) | Money record | Kept; `resolved_by` names an admin by id |
| `billing.ledger_entries` | id, txn_id, account, owner_id, amount_paise, direction, ref_type, ref_id, created_at, lot_id, currency | `owner_id = :user` | money: ledger | The double-entry ledger (ADR 0014), append-only; lot_id names the lot of credit a renter's entry draws from or adds to (ADR 0039) | Money record | Kept: owner_id is the opaque id |
| `billing.credit_lots` | id, user_id, kind, source_type, source_id, amount_paise, remaining_paise, expires_at, created_at, currency | `user_id = :user` | money: creditLots | Each lot of a renter's credit, free or bought, what's left and when free credit expires (ADR 0039) | Money record | Kept: at zero once free credit is forfeited and bought credit refunded |
| `billing.topups` | id, user_id, amount_paise, currency, receipt, order_id, status, payment_id, method, **card_network**, **card_last4**, failure_reason, credited_by, txn_id, created_at, updated_at, paid_at, provider, tax_minor, checkout_url | `user_id = :user` | money: topUps | Each top-up (ADR 0039, ADR 0066): its provider's (Razorpay's or Stripe's) order and payment ids, the method, and for a card only its network and last four digits; no card data ever reaches us. The page to pay on is cleared once it's paid | Money record | Kept by the provider's ids; the card's network and last four digits cleared |
| `billing.payer_hashes` | topup_id, key_version, user_id, **hash**, created_at | `user_id = :user` | — | A keyed hash (HMAC-SHA-256 under a secret pepper) of the UPI ID a payment came from, never the ID, used only for the linked-accounts signal "same payer". LEGAL(confirm): the privacy notice must say this is kept and why | Money record | Kept with the payment: useless without the pepper, and how a banned person who returns is noticed |
| `billing.billing_details` | user_id, state_code, **gstin**, **business_name**, updated_at | `user_id = :user` | money: billingDetails | The renter's state (CGST and SGST or IGST) and, for a business invoice, its GSTIN and name (ADR 0039) | Until deletion | Deleted |
| `billing.invoices` | id, number, financial_year, sequence, kind, user_id, topup_id, credit_note_for, period_start, period_end, taxable_paise, cgst_paise, sgst_paise, igst_paise, total_paise, **document**, issued_at, currency, sales_tax_minor | `user_id = :user` | money: invoices | Every invoice, receipt and credit note as issued; the document holds the buyer's GSTIN and business name when given, and outside India (ADR 0066) the name, address and tax number they gave Stripe as they paid, which the invoice must name and nothing else keeps | Money record (`legal.retention.money-records`), append-only | Kept: the law requires invoices |
| `billing.invoice_counters` | financial_year, last_number | — | — | The gap-free document numbers of each financial year | Money record | Kept: no person in it |
| `billing.credit_refunds` | id, user_id, cause, requested_paise, approved_paise, **note**, ticket_id, ticket_number, status, decided_by, decision, requested_at, decided_at, finished_at, version, currency | `user_id = :user` | money: refunds | Refunds of bought credit, asked for or made at deletion (ADR 0039); the note is the renter's own words | Money record | Kept by id; the note cleared |
| `billing.refund_parts` | id, refund_id, topup_id, payment_id, lot_id, amount_paise, receipt, razorpay_refund_id, status, failure_reason, created_at, updated_at, currency, tax_minor | — | — | Each payment's part of a refund, by its provider's ids | Money record | Kept: no person in it beyond the refund's id |
| `billing.topup_failures` | payment_id, user_id, topup_id, failed_at | `user_id = :user` | — | Failed payments, for pausing top-ups after more than 5 in an hour | `rule: topup-failures` | Deleted |
| `billing.payment_events` | event_id, event, payment_id, order_id, refund_id, dispute_id, received_at | — | — | Each Razorpay webhook handled, by its event id, so a repeat changes nothing; Razorpay's ids only, never the payload (which names the payer) | Money record | Kept: no person in it |
| `billing.payment_reconciliation_runs` | id, day, trigger, started_at, finished_at, payments, refunds, found, open, failure | — | — | Each day Razorpay's payments and refunds were compared with ours (ADR 0039) | Money record | Kept: no person in it |
| `billing.payment_mismatches` | id, kind, subject, payment_id, topup_id, user_id, our_paise, their_paise, our_status, their_status, detail, state, first_run_id, last_run_id, found_at, last_found_at, closed_at, closed_by, close_reason, version, currency | `user_id = :user` | — | Where a payment provider and our ledger disagreed, by the provider's ids, for an admin to put right | Money record | Kept by id: the amounts and Razorpay's ids, nothing else about the person |
| `billing.chargebacks` | id, dispute_id, payment_id, topup_id, user_id, amount_paise, currency, reason_code, phase, status, respond_by, deducted_paise, frozen_paise, lost_paise, released_paise, outcome, opened_at, received_at, updated_at, settled_at, tax_minor | `user_id = :user` | money: chargebacks | Disputes the renter's bank raised on a payment, the credit frozen for each and how it ended (ADR 0039) | Money record | Kept by id; an open one stops the deletion until it's settled |
| `billing.idempotency_keys` | user_id, idempotency_key, request_hash, state, response_status, response_location, **response_body**, locked_at, created_at, expires_at | `user_id = :user` | — | As identity's | `rule: idempotency-keys` | Deleted |
| `billing.wallets` | user_id, balance_paise, reserved_paise, version, updated_at, currency | `user_id = :user` | money: wallet | The ledger's cached balance | Money record | Kept, at zero after the leftover credit is forfeited |
| `billing.fx_conversions` | txn_id, quote_id, settlement_id, credited_currency, credited_minor, debited_currency, debited_minor, created_at | — | — | What a ledger transaction converted, and at which rate: ids only | Money record | Kept |
| `billing.fx_quotes` | id, set_id, currency, margin_basis_points, created_at | — | — | A day's rates with our margin, shared by everyone who pays in a currency: nobody in it | Money record | Kept |
| `billing.fx_rates` | set_id, currency, minor_per_eur | — | — | Each currency's rate in a day's set: nobody in it | Money record | Kept |
| `billing.fx_rate_sets` | id, source, as_of, fetched_at | — | — | Each day's reference exchange rates (ADR 0066): nobody in it | Money record | Kept |
| `billing.reservations` | id, user_id, session_id, amount_paise, status, created_at, released_at, committed_paise, committed_as_of, currency | `user_id = :user` | — | Holds | Money record | Kept |
| `billing.reservation_changes` | id, reservation_id, session_id, reason, before_paise, after_paise, txn_id, created_at | `session_id in (:sessions)` | — | Every hold change, append-only | Money record | Kept |
| `billing.credit_grants` | id, user_id, amount_paise, **reason**, granted_by, idempotency_key, txn_id, created_at, currency | `user_id = :user` | money: creditGrants | Free credit given (granting-credits.md); the reason is an admin's text | Money record | Kept; the reason was written by an admin and must not name the person |
| `billing.credit_grant_reversals` | id, grant_id, **reason**, reversed_by, txn_id, created_at | — | — | | Money record | Kept |
| `billing.payout_holds` | dispute_id, session_id, held_at, released_at | `session_id in (:sessions)` | — | Earnings held while a report is open | Money record | Kept |
| `billing.payout_sessions` | payout_id, host_id, session_id, amount_paise | `host_id in (:hosts)` | — | The sessions each payout paid a machine for, so a refund after it is a clawback (ADR 0040) | Money record | Kept: ids only |
| `billing.clawbacks` | id, owner_id, host_id, session_id, cause, cause_txn_id, amount_paise, from_balance_paise, owed_paise, recovered_paise, waived_paise, state, created_at, settled_at, waived_by, **waive_reason**, version, currency | `owner_id = :user` | — | Earnings refunded to a renter after they were paid out: what the balance covered, what's owed and recovered, what an admin waived (ADR 0040); the waive reason is an admin's text | Money record | Kept by id; what's still owed stays a receivable |
| `billing.reconciliation_runs` | id, trigger, finished_at, ledger_debits_paise, ledger_credits_paise, mismatches | — | — | The nightly wallet check | `rule: reconciliation-runs` | Kept |
| `billing.reconciliation_mismatches` | run_id, position, kind, user_id, wallet_paise, expected_paise | `user_id = :user` | — | | With its run | Kept |
| `billing.reconciliation_checks` | run_id, position, name, found | — | — | Each of the ledger's checks in a run, and how many findings (ADR 0055) | With its run | Kept: no person in it |
| `billing.adjustments` | id, template, **reason**, **reference**, corrects_month, reverses_id, approval_id, txn_id, requested_by, created_at | — | — | Manual adjustments, each another admin's approval (ADR 0055); the reason and reference are an admin's text, about the money, and the owners are the ledger's ids | Money record | Kept |
| `billing.settlements` | id, provider, currency, amount_paise, transfers_minor, fees_paise, tax_paise, status, utr, settled_at, fetched_at, state, txn_id, returned_txn_id, version | — | — | Each settlement Razorpay or Stripe made to our bank (ADR 0055, ADR 0066) | Money record | Kept: no person in it |
| `billing.settlement_items` | id, settlement_id, provider, currency, entity_id, type, credit_paise, debit_paise, fee_paise, tax_paise, source_minor, source_currency, our_paise, our_id, match, state, resolution, adjustment_id, **reason**, resolved_by, resolved_at, found_at, version | — | — | What each settlement carried, by the provider's ids, and how it matches ours; the reason is an admin's text | Money record | Kept |
| `billing.ca_packs` | id, month, files, manifest_sha256, actor, approval_id, created_at | — | — | Each CA pack made, its manifest's hash; the pack itself, with whole PANs, is never kept (ADR 0055) | Money record | Kept: no person in it |
| `billing.earnings_weeks` | week_start, last_owner, told, done_at | — | — | As the next, for every owner in India's week, until the release that read it is gone | Kept: one row a week | Kept: no person beyond an opaque id |
| `billing.earnings_zone_weeks` | zone, week_start, last_owner, told, done_at | — | — | How far telling the owners of a time zone what their week earned has got (ADR 0026, ADR 0066): the last owner told, by opaque id | Kept: one row a week and time zone | Kept: no person beyond an opaque id |
| `billing.periods` | month, state, version, updated_at | — | — | Closed months (ADR 0055) | Money record | Kept: no person in it |
| `billing.period_events` | id, month, action, **reason**, actor, approval_id, created_at | — | — | Each month closed or reopened, by which admin and why | Money record | Kept |

### payouts (money records)

A host's PAN, where their payouts go and the payouts themselves (ADR 0040). The PAN and the payouts are what the tax filings need, so they're money records, kept by opaque id for `legal.retention.money-records` (8 years, LEGAL(confirm)); the UPI IDs and the names banks gave for them are cleared on erasure.

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `payouts.pans` | user_id, **pan_sealed**, **pan_lookup**, **pan_last4**, **name**, holder, state, checked, verifier, submitted_at, decided_at, decided_by, **reason**, version, country, tax_type | `user_id = :user` | money: pan | The PAN (sealed under `payouts.pan.key`, shown by its last four) and the name as on it: a host's before their first payout, a renter's before buying past `legal.payouts.renter-pan-above-paise` in a year; the tax deducted at source is filed under it. Outside India (ADR 0066) the name a host gave and, for a business, its country's tax number, sealed and shown the same way | Money record (the tax filings), LEGAL(confirm) | Kept: a tax record, by opaque id |
| `payouts.methods` | id, user_id, **vpa**, state, validation_id, fund_account_id, account_status, **registered_name**, name_match_score, **failure**, checked_at, confirmed_at, hold_until, ended_at, decided_by, **reason**, version, provider | `user_id = :user` | hosting: payoutMethods | Each UPI ID the host checked, as RazorpayX checked it (the name the bank has for it), and where payouts go. Outside India (ADR 0066) only the id of the host's own Stripe account and how it stands: their identity papers and bank details go to Stripe and never reach us | Money record | Cleared: the UPI ID, the bank's name for it and the words about it; the provider's ids stay |
| `payouts.payouts` | id, user_id, run_id, kind, method_id, fund_account_id, gross_paise, tds_paise, fee_paise, net_paise, tds_section, tds_basis_points, financial_year, status, razorpayx_id, utr, status_reason, status_source, status_description, earned_since, attempts, last_error, created_at, sent_at, processed_at, ended_at, updated_at, sending_until, currency, provider | `user_id = :user` | hosting: payouts | Each payout: gross, tax deducted, net, its provider's status and the bank's reference | Money record | Kept: ids and amounts only |
| `payouts.forfeits` | id, user_id, amount_paise, **statement**, created_at, currency | `user_id = :user` | hosting: earningsGivenUp | Earnings given up in writing to delete an account without a payout method; the person's own words are the record of it | Money record | Kept: the written consent |
| `payouts.final_payouts` | user_id, requested_at | `user_id = :user` | — | A deletion waiting for its final payout | Until the erasure | Deleted |
| `payouts.runs` | id, kind, payday, trigger, started_at, finished_at, owners, payouts, total_paise, failure, state, version, released_at, released_by, approval_id, pays_at | — | — | Each weekly or admin's batch, previewed and then released (ADR 0055) | Money record | Kept: no person in it |
| `payouts.batch_items` | run_id, user_id, gross_paise, recovered_paise, held_paise, tds_paise, fee_paise, net_paise, upi_masked, left_out, payout_id, currency | `user_id = :user` | — | Each host in a batch, as previewed; the UPI ID only masked, before the @ hidden | Money record | Kept |
| `payouts.events` | event_id, event, payout_id, validation_id, received_at | — | — | Each RazorpayX webhook handled, by its event id; RazorpayX's ids only, never the payload (which names the UPI ID) | Money record | Kept: no person in it |
| `payouts.reconciliation_runs` | id, day, trigger, started_at, finished_at, payouts, found, open, failure | — | — | Each day RazorpayX's payouts were compared with ours | Money record | Kept: no person in it |
| `payouts.mismatches` | id, kind, subject, payout_id, user_id, our_paise, their_paise, our_status, their_status, detail, state, first_run_id, last_run_id, found_at, last_found_at, closed_at, closed_by, **close_reason**, version, currency | `user_id = :user` | — | What the payout reconciliation found wrong; the close reason is an admin's text | Money record | Kept by id |
| `payouts.balance_checks` | id, payday, checked_at, balance_paise, due_paise, short, failure | — | — | RazorpayX's balance against the next run, the day before | Money record | Kept: no person in it |
| `payouts.idempotency_keys` | user_id, idempotency_key, request_hash, state, response_status, response_location, **response_body**, locked_at, created_at, expires_at | `user_id = :user` | — | As identity's (a UPI ID check's answer) | `rule: idempotency-keys` | Deleted |

### privacy

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `privacy.exports` | id, user_id, state, requested_at, ready_at, expires_at, size_bytes, attempts | `user_id = :user` | — | "Download my data": one at a time, one a day; the zip is in storage at `exports/` | The row: the account's life; the zip: `rule: exports` | Deleted, with the zip |
| `privacy.deletion_requests` | id, user_id, state, legal_order, requested_at, confirm_token_hash, confirm_expires_at, confirmed_at, delete_after, reminded_at, cancelled_at, erasing_since, step, **address**, **identities**, erased_at | `—` | — | A request to delete the account and the erasure's progress; the address and the sign-in identities only while the erasure runs | The account's life; once erased, the row by id only | Kept: by id only; the address and identities are cleared as the erasure ends |
| `privacy.cancel_links` | token_hash, request_id, created_at | — | — | One-click cancel links, hashed | With the request | Kept: hashes only |
| `privacy.erased_users` | user_id, erased_at | — | — | Every account erased, by opaque id, append-only: a restore of the database erases them again | `legal.retention.backups` after the erasure at least; kept, as long as a backup could hold them | Kept: the opaque id is the record |

### support

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `support.tickets` | id, number, user_id, topic, status, **reply_to**, session_id, host_id, created_at, updated_at, due_at, resolved_at, version | `user_id = :user` | messages: supportTickets | Messages to support (ADR 0037), from the Contact page or Account, Help; a privacy request or grievance has a due date. A signed-out sender has no user id, only the address | `rule: support-tickets`, a year after resolved, LEGAL(confirm) | Cleared: the address |
| `support.broadcasts` | id, **subject**, **body**, audience, tag, min_agent_version, max_agent_version, email, send_at, state, reached, created_by, **reason**, created_at, sent_at, version, last_person | — | — | Broadcast notices (ADR 0056): an admin's words to many, who it was for and how many it reached, never who by name; each person's copy is their notification | Kept with the audit log that records it | Kept: an admin's id and words |
| `support.messages` | id, ticket_id, author, admin_id, **body**, created_at | `ticket_id in (select id from support.tickets where user_id = :user)` | messages: supportTickets | What the person wrote and what we answered | With its ticket | Cleared: the words |

### messaging

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `messaging.threads` | id, renter_id, host_id, opened_at, active_at, version | `renter_id = :user or host_id = :user` | messages: messageThreads | One conversation for each renter and host (ADR 0078), opened by a session that ran between them, never by either of them | `rule: message-threads`, 2 years after the last message | Kept for the other side, with the erased person's messages gone; they show as a closed account |
| `messaging.thread_sessions` | session_id, thread_id, gpu, started_at | `thread_id in (select id from messaging.threads where renter_id = :user or host_id = :user)` | messages: messageThreads | The sessions between them, for the chips: the GPU only, never the laptop's name | With its thread | Kept for the other side |
| `messaging.messages` | id, thread_id, sender, sender_id, kind, **body**, **body_sealed**, session_id, created_at, hidden_at, hidden_by, **hidden_reason**, version | `sender_id = :user` | messages: messageThreads | What each side wrote (each person's export holds only what they sent); a hidden message is kept for its report and an appeal, shown to admins only. The words are sealed at rest under `messaging.seal-key` with the thread and message as associated data (ADR 0079), opened only in the server; `body` holds only lines written before that, until the backfill seals them, and goes in a later release | With its thread | Cleared: the words, the sender, the session and an admin's reason for hiding it; the line stays, marked erased, so the other side's history makes sense |
| `messaging.read_positions` | thread_id, side, last_read, read_at | `thread_id in (select id from messaging.threads where renter_id = :user or host_id = :user)` | — | Where each side has read to, for the unread counts | With its thread | Kept |
| `messaging.blocks` | thread_id, side, blocked_at | `thread_id in (select id from messaging.threads where renter_id = :user or host_id = :user)` | — | A side that blocked the other | With its thread | Kept |
| `messaging.digests` | thread_id, side, sent_at | `thread_id in (select id from messaging.threads where renter_id = :user or host_id = :user)` | — | When each side was last emailed about unread messages: at most once an hour | With its thread | Kept |
| `messaging.reports` | id, thread_id, message_id, reporter, reporter_id, reason, **details**, created_at, state, resolved_at, resolved_by, outcome, version | `reporter_id = :user` | reports: messageReports | A report of a conversation, the only way an admin reads one; each read is in the audit log | With its thread | Cleared: the reporter and their words |
| `messaging.restrictions` | user_id, until, **reason**, restricted_by, restricted_at, version | `user_id = :user` | — | Someone Trust & Safety stopped sending for a while | Until replaced or lifted | Deleted |
| `messaging.idempotency_keys` | user_id, idempotency_key, request_hash, state, response_status, response_location, **response_body**, locked_at, created_at, expires_at | `user_id = :user` | — | A send or a report answered once: a send's record keeps only its message's id and a keyed fingerprint of the request, never the words, and a repeat's answer is rebuilt from the sealed message (ADR 0079) | `rule: idempotency-keys` | Deleted |
| `messaging.sealing_progress` | only_row, plain_messages, counted_at | — | — | How many messages the backfill left in plain words, for the release that drops the plain column (ADR 0079) | Always | Kept (no personal data) |

### trust, notifications

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `trust.ended_sessions` | session_id, renter_id, host_id, state, started_at, ended_at, recorded_at | `renter_id = :user` | — | Trust's own copy of what ratings and reports need (ADR 0028) | Money record | Kept |
| `trust.ratings` | session_id, renter_id, host_id, stars, **comment**, rated_at, changed_at | `renter_id = :user` | reports: ratings | A renter's rating of a host | With the session | Cleared: the comment and the author (renter_id); the stars stay for the host's average |
| `trust.host_ratings` | host_id, average_stars, count_at_least, refreshed_at | `host_id in (:hosts)` | — | A host's average, worked out daily | With the host | Kept |
| `trust.rating_tags` | session_id, tag, tagged_at | `session_id in (select session_id from trust.ratings where renter_id = :user)` | reports: ratings | The quick tags a renter tapped on a rating (ADR 0028's addendum), counted for the host's card and the host-quality queue | With its rating | Kept: once the rating's author is cleared, a tag is no one's |
| `trust.rating_dismissals` | session_id, renter_id, dismissed_at | `renter_id = :user` | reports: ratingAsksDismissed | "Not now" on the ask for a session's rating, so it stays hidden on every device and no reminder follows | With the session | Deleted |
| `trust.rating_reminders` | session_id, renter_id, sent_at | `renter_id = :user` | reports: ratingReminders | The one reminder email a session gets, and the day's one a renter gets | With the session | Deleted |
| `trust.host_rating_stars` | host_id, stars, count_at_least | `host_id in (:hosts)` | — | How many renters gave a host each number of stars, rounded down to fives, worked out daily | With the host | Kept |
| `trust.host_rating_tags` | host_id, tag, count_at_least | `host_id in (:hosts)` | — | How many renters tapped each quick tag on a host, rounded down to fives, worked out daily | With the host | Kept |
| `trust.host_quality_items` | id, host_id, reason, detail, opened_at, closed_at, closed_by, **close_note** | `host_id in (:hosts)` | — | A host whose renters' stars or problem tags ask an admin to look (ADR 0053); the host never sees it | With the host | Kept: a record of what was looked at |
| `trust.host_flags` | id, host_id, dispute_id, reason, flagged_by, created_at | `host_id in (:hosts)` | — | A mark an admin put on a host's record when resolving a report on one of its sessions (ADR 0039), for the host score; the host never sees it, and it names no renter | With the host | Kept |
| `trust.disputes` | id, session_id, renter_id, reason, **details**, state, created_at, **resolution_reason**, resolved_by, resolved_at, refund_paise, commission_refund_paise, host_refund_paise, refund_txn, version | `renter_id = :user` | reports: reports | A renter's report about a session; a refund is a money record | Money record | Cleared: details and resolution reason; kept as a money record |
| `trust.enforcement_templates` | id, role, step, title, body, clause | — | — | The ladder's wording. Each clause is LEGAL(confirm) | Kept: no person | Kept: no person |
| `trust.enforcements` | id, user_id, role, step, template_id, limit_kind, limit_hours, ends_at, strike_expires_at, state, **reason**, enforced_by, created_at, ended_at, version | `user_id = :user` | reports: enforcements | Warnings, limits, suspensions and bans (ADR 0053): what was decided about the person, and why | The account's life | Cleared: the reason goes; the step stays by id, so a ban still stands |
| `trust.appeals` | id, enforcement_id, user_id, **body**, attachments, state, decided_by, **decision_reason**, same_reviewer, created_at, decided_at, version | `user_id = :user` | reports: appeals | A person's appeal, and how it was decided | The account's life | Cleared: their words, the attachments and the reason go; the outcome stays |
| `trust.abuse_items` | id, session_id, attempt, renter_id, host_id, state, action, banned, created_at, updated_at, resolved_at, resolved_by, **resolution**, refund_txn, refund_paise, version | `renter_id = :user` | reports: abuseReviews | A session whose host's runner flagged it, or stopped it, for software no renter may run on a host's GPU (ADR 0038), what was done automatically, and how an admin settled it | `rule: abuse-reviews`: a year after it was settled, LEGAL(confirm); an open one is never deleted | Cleared: the admin's reason for settling it; the rest stays by id |
| `trust.abuse_signals` | id, item_id, kind, detail, sha256, count, stopped, at | `item_id in (select id from trust.abuse_items where renter_id = :user)` | reports: abuseSignals | Each thing seen on an item: a listed program's name or build, a listed pool's domain, dropped connections, a mining-like pattern of numbers | `rule: abuse-reviews` | Kept: a program on the blocklist, a domain on it, or numbers; nothing the renter typed or chose |
| `trust.abuse_notes` | id, item_id, author_id, **note**, at | `item_id in (select id from trust.abuse_items where renter_id = :user)` | reports: abuseNotes | An admin's notes on an item | `rule: abuse-reviews` | Cleared: the words |
| `trust.blocklist_additions` | id, item_id, sha256, name, kind, **reason**, added_by, created_at, version | — | — | A build an admin confirmed as abuse from a review item, waiting to go on the signed blocklist (ADR 0038, ADR 0041): a program's name and hash, nothing of the renter | Until an admin takes it off | Kept: a program's name and hash, the admin's id and their typed reason (no renter) |
| `trust.behavior_samples` | session_id, attempt, minute_index, host_id, util_pct, memory_pct, pcie_kb_s, net_out, net_in, printed, conn_drops, at | `session_id in (:sessions)` | reports: behaviour | What each job did each minute it ran: GPU use, the share of its memory, the traffic over the PCIe bus, bytes over the network, lines printed (a count, never a word), connections dropped; for the review of abuse only (ADR 0038), never billed on and never shown to a host | `rule: behaviour-samples`: 90 days, LEGAL(confirm) | Kept: numbers by session id |
| `trust.idempotency_keys` | user_id, idempotency_key, request_hash, state, response_status, response_location, **response_body**, locked_at, created_at, expires_at | `user_id = :user` | — | As identity's | `rule: idempotency-keys` | Deleted |
| `notifications.notifications` | id, user_id, kind, dedupe_key, **title**, **body**, link, site, created_at, in_app, read_at, email_wanted, email_claimed_at, email_sent_at | `user_id = :user` | messages: messages | The in-app list and each email (ADR 0026) | `rule: notifications` | Deleted, after the last email is sent |
| `notifications.preferences` | user_id, kind, email, in_app, updated_at | `user_id = :user` | messages: choices | What the person chose to be told | The account's life | Deleted |
| `notifications.email_suppressions` | **address_hash**, reason, event_id, created_at | `address_hash = :address_hash` | — | Addresses that bounced or complained, as SHA-256 only | Until cleared by hand (email.md) | Deleted for the person's address |
| `notifications.email_days` | day, emails | — | — | How many emails a local stack has sent today on a free plan; empty in production | Always | Kept (no personal data) |

### queues

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `queues.items` | id, type, source_id, subject_kind, subject_id, person_id, title, link, sla, opened_at, state, assignee_id, claimed_at, last_action_at, first_reply_at, paused_since, paused_ms, due_at, soon_at, breached_at, money_paise, currency, running_session, score, override_score, **override_reason**, sort_key, resolved_at, created_at, version | `person_id = :user` | — | The console's one inbox (ADR 0053): what's waiting for an admin, who's on it and its timers. The work itself stays in its own module, which is where a person's export finds it; the title names no one | The account's life | Cleared: the person and the admin's reason go; the row stays for the counts |
| `queues.sla_targets` | sla, first_minutes, resolve_minutes, pauses, legal, updated_by, updated_at, version | — | — | The targets the timers run to | Kept: no person | Kept: no person |
| `queues.macros` | id, type, name, current, retired_at, created_at, version | — | — | Reply templates by kind of work | Kept: no person | Kept: no person |
| `queues.macro_versions` | macro_id, number, body, set_status, add_tag, set_priority, written_by, written_at | — | — | Each version of a macro: variables, never anyone's details. Who wrote it is an admin's id | Kept: no person | Kept: no person |
| `queues.bulk_batches` | id, requested_by, list, action, **reason**, state, total, undoable, heartbeat_at, finished_at, undo_until, undone_at, created_at | — | — | A bulk action by an admin: its reason can't hold contact details (`@NoContactDetails`), and names no one's account | Kept with the audit log's own record of it | Kept: not about a person |
| `queues.bulk_items` | batch_id, item_id, position, before, after, state, failure | — | — | What a bulk action did to each item, by ids | With its batch | Kept: no person |

### images

Renters' own container images (ADR 0042). A private image's file paths and config are the renter's, so what a check found is theirs too while only their image names its digest.

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `images.images` | id, user_id, **reference**, registry, repository, login_id, private, digest, state, reason, detail, attempts, claimed_by, claim_expires_at, phase, done_bytes, total_bytes, created_at, updated_at, checked_at, last_used_at, version | `user_id = :user` | files: images | Each image a renter submitted, its check and the digest that is the only thing a session of it runs | `rule: images`: 180 days after it was last booked or checked | Deleted |
| `images.registry_logins` | id, user_id, registry, **username**, **sealed_token**, created_at, last_used_at | `user_id = :user` | files: registryLogins | A private registry's read-only token, sealed under `images.registry-token.key`, opened only to pull; the export has the registry and user name, never the token | `rule: registry-tokens`: 30 days after it was last used, LEGAL(confirm) | Deleted |
| `images.scans` | digest, compressed_bytes, unpacked_bytes, layers, cuda_require, cuda_version, cuda_needed, **entrypoint**, **cmd**, **working_dir**, image_user, has_shell, critical, high, medium, low, vulnerabilities, **secrets**, trivy_version, checked_at, blocklist_version, blocked_reason, blocked_detail, blocked_at, **blocked_path** | `digest in (select digest from images.images where user_id = :user)` | — | What a digest's check found, cached for every renter who has that image; a secret is its file and kind, never the secret | `rule: image-scans`: 30 days after no renter's image names it | Deleted when no other renter's image names it |
| `images.scan_executables` | digest, sha256, **path**, layer | `digest in (select digest from images.images where user_id = :user)` | — | Every ELF file's SHA-256, so a newer blocklist judges the image again | With its scan | Deleted with its scan |
| `images.idempotency_keys` | user_id, idempotency_key, request_hash, state, response_status, response_location, **response_body**, locked_at, created_at, expires_at | `user_id = :user` | — | As identity's (a response never holds the token) | `rule: idempotency-keys` | Deleted |

### Shared

| Table | Columns (personal in bold) | Whose | Export | Why | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `modulith.event_publication` | id, listener_id, event_type, **serialized_event**, publication_date, completion_date, status, completion_attempts, last_resubmission_date | `completion_date is not null and strpos(serialized_event, cast(:user as text)) > 0` | — | Durable events between modules; an event carries ids and sometimes a name | Completed: `rule: event-publications` | Deleted: completed ones naming them |
| `flyway.flyway_schema_history` | installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success | — | — | Flyway's own record | Always | Kept (no personal data) |

## Object storage

One bucket for sessions (`sessions.storage.bucket`), one for releases, one for backups. Keys are built only in `StorageLayout` (and `ExportLayout` for exports); every literal prefix in the control plane's source must appear here.

| Prefix | What | Personal | Kept | On erasure |
| --- | --- | --- | --- | --- | --- | --- |
| `uploads/` + `{id}/` | One upload | Below | `rule: uploads` | Below |
| `files/` (in an upload) + `{path}` | A renter's uploaded files, paths kept (ADR 0022) | The files and their names | `rule: uploads` | Deleted, then listed again to prove nothing is left |
| `sessions/` + `{id}/attempt-{n}/` | One attempt's objects | Below | Below | Below |
| `checkpoints/` (in an attempt) | The job's checkpoints | The renter's model state | `rule: checkpoints`, 7 days after the session ends | Deleted and verified |
| `outputs/` (in an attempt) | What the job gave back | The renter's results | `rule: outputs`, 30 days after the session ends | Deleted and verified |
| `logs/` (in an attempt) | The job's own output | Whatever the job printed | `rule: outputs`, with the outputs | Deleted and verified |
| `exports/` + `{id}/data.zip` | A person's "Download my data" zip | Everything above | `rule: exports`, 7 days after it's ready | Deleted and verified |
| `erasures/` + `{user}` | The erased list outside the database (ADR 0037): one object a person, holding only when; a restore re-applies every one | No: an opaque id | As long as `privacy.erased_users` | It is the erasure's record |
| `speedtest/` + `{host}/probe` | A host's upload speed test (no person) | No | Overwritten each test | Deleted with the host |
| `web/` | Not a storage prefix: source paths in the web app's source maps, read to name a browser error's line | No | Per release | Nothing |
| `<env>/idleo-database/base/` (backups bucket) | The database's base backups (CloudNativePG's Barman Cloud plugin, ADR 0047); `wals/` beside it, its WAL. In R2, encrypted at rest | Everything in the database | 30 days (the ObjectStore's retention policy), LEGAL(confirm) | Stays up to 30 days; a restore re-applies every erasure (`privacy.erased_users`) |
| `basebackups_005/` (./start.sh's backups bucket) | The development stack's WAL-G full backups; `wal_005/` its WAL, in its local MinIO, OpenPGP-encrypted with the development key | Everything in that database | 30 days (`ops/postgres/backup-full`) | Stays up to 30 days; development data only |
| `stable/` (releases bucket) | The signed release manifest and setup programs | No | Per release | Nothing |

## Valkey

Only state that may expire; never anything financial (ADR 0013).

| Key | What | Personal | Kept |
| --- | --- | --- | --- |
| `agentgateway:presence:{host}` | Which instance holds a host's stream | No | Expires with the presence lease |
| `agentgateway:telemetry:{host}` | 60 one-minute telemetry points | No | Expires; overwritten |
| `agentgateway:commands:{host}`, `sessions:changes` | Pub/sub hints, not stored | No | Not stored |
| `limits:requests:user:{id}:{window}`, `limits:requests:ip:{address}:{window}`, `limits:log-reads:…`, `limits:vitals:ip:{address}:…`, `limits:cli-logins:ip:{address}:…`, `limits:host-links:ip:{address}:…` | Request counters (ADR 0025) | An IP address | Expires after its window (a minute or an hour) |

## Logs, metrics and traces

| What | Personal | Kept |
| --- | --- | --- |
| The control plane's logs (structured JSON, to Grafana Cloud's Loki) | Ids only: `LogScan` fails the build when a test's logs hold an email, a token, a file path or name, or an IP | 14 days (monitoring.md) |
| Metrics (Prometheus) | Labels are codes only: no user, host, session or file in any label (`TelemetryPrivacyTests`) | 14 days |
| Traces (Tempo) | Span attributes: the HTTP method, route template and status; the URL path, which holds ids; no query string, header, body or IP (`TelemetryPrivacyTests`) | 14 days |
| The audit log's off-site copy (ADR 0051; R2, `audit/<year>/<day>.ndjson.gz`, docs/runbooks/audit-chain.md) | Each audit row as in `identity.audit_log`: ids, an admin's free-text reason, the admin's or owner's **address** and **browser** | `legal.retention.audit-log`, 8 years, LEGAL(confirm); locked, so it can't be shortened | Kept: ids only |
| The Kubernetes API's audit log (ADR 0048; `/var/lib/rancher/k3s/server/logs/audit.log` on the server, docs/runbooks/audit-log.md) | Operators only, never a renter or host: the **kubeconfig user's name** and the **source address** of each read of a Secret, shell or port into a pod, and RBAC change. Metadata only, never a body or a Secret's value | Rotated by k3s: 100 MB a file, compressed, kept 180 days for CERT-In, at most 100 files (`deploy/k3s/server/config.yaml`); never copied off the server but into an incident's private record |
| The server's system and access logs (`/var/log/idleo/` on the server, in Mumbai at AWS or Bengaluru at DigitalOcean as `IDLEO_SERVER_PROVIDER` in `deploy/domain.env` says (ADR 0080), `infra/server/keep-logs.py`, docs/runbooks/server-logs.md) | The system journal (SSH sign-ins with the operator's **address**, the firewall's refusals with the sender's **address**) and every pod's output: Traefik's access log, each request's **client address**, host, method, status, sizes and duration (never the path, a query or a header); the control plane's own lines, ids only | 180 days, as CERT-In asks, then deleted; root only; never copied off the server but into an incident's private record |
| Browser vitals and errors (`/v1/vitals`) | Route and release as codes; an error's message with anything shaped like an email, a token or a path removed | As logs and metrics |
| The agent's logs on a host | The agent's own lines, ids only | On the host, rotated |
| The job's logs on a host | Uploaded to `logs/` above; the file nerdctl keeps of what a job prints is on the session's encrypted scratch disk too (ADR 0038), so it goes with it | Session end |
| A host's disk (the Linux distribution's virtual disk) | A renter's files, checkpoints, outputs and what the job prints are on the session's LUKS2 volume, whose random key lives only in the runner's memory; at the end the volume is closed, its header erased and its image deleted, so a copy of the virtual disk holds nothing readable of a session. `HostileTest 15` scans the whole disk for a marker. A host with admin rights can still read a *running* job's memory | Session end |
| The runner's DNS for a session (ADR 0038) | It forwards each question to the public resolvers and answers none itself but a mining pool's name on the blocklist (refused). It writes no question down, counts none and keeps none; only a refused pool's listed domain goes to a review item | Nothing |

## Outside our servers

| Where | What | Kept | On erasure |
| --- | --- | --- | --- |
| The sign-in provider (Firebase Authentication, Google Identity Platform) | Email, name, phone number (ADR 0068), the provider account behind it, sign-in times and addresses | Google's terms | The identity is deleted through `SignInAccounts` (Admin API) |
| SMS for sign-in codes (Identity Platform's, through Google's carriers; reCAPTCHA SMS defense scores the ask) | The phone number and the code, to send it; reCAPTCHA's signals about the browser | Google's terms | The number goes with the provider account |
| The email provider (Resend) | Each email: address, subject, body | 30 days of logs (email.md) | Ages out |
| RazorpayX (Razorpay's payouts, ADR 0040) | A host's contact (the name on their PAN, our opaque user id), their UPI ID and the bank's name for it, each payout | Razorpay's terms; the law's for payment records | Kept by RazorpayX as a payment record; our side clears the UPI ID |
| A PAN provider (none chosen yet, ADR 0040) | Once one is: the PAN and the name, to check them | The provider's terms | Not sent anywhere until one is chosen |
| The person's browser | Upload progress (IndexedDB: file names and parts' ETags), the sign-in SDK's own token store, a random id for the device the SMS limits count (`idleo.device`, ADR 0068) | Until they clear it | Theirs |
| The person's browser: the kept figures (IndexedDB `idleo.home-cache`, ADR 0049), so a returning person's own screens draw before sign-in loads | Of the account only what the frame draws: display name, the part of the email before the @, status, whether the notices are accepted, the unread count (never the whole address, how they sign in, or a date). Their wallet, session list, template names, machines, each machine, earnings | A day, or until sign-out, or until another user signs in here | Theirs; a device-local copy of what they can already see, cleared on sign-out |
| The command line and SDK (`idleo`) | The key (keychain or a 0600 file), uploads' progress, pending bookings | Until `logout` | Theirs |
| A host's machine | While a session runs: the renter's inputs, scratch disk (encrypted, ADR 0038) and container, and the renter's own image (ADR 0042), which may hold their code; the host's image store isn't encrypted | Deleted at session end, the image too | Nothing left |
| The image scanner (our server, ADR 0042) | A renter's image while it's checked: its blobs on the scanner's own scratch disk, and a private registry's token in memory | Deleted when the check ends | Nothing left |
| The renter's registry (Docker Hub, GHCR, quay.io, NGC, their own) | Our pulls of their image, with their token for a private one | The registry's terms | Theirs |

## Why we may, and what each law asks

One way of working meets all four laws (ADR 0066): the shortest time any of them gives, for everyone. LEGAL(confirm) for every line.

| Purpose | What | Lawful basis (GDPR and UK GDPR) | Under India's DPDP Act |
| --- | --- | --- | --- |
| Running the account and what's booked | The account, sessions, uploads, machines, what people are told | Contract (6(1)(b)) | Consent, given with the Terms |
| Taking and paying money | Top-ups, invoices, payouts, the ledger | Contract (6(1)(b)), and legal obligation (6(1)(c)) for keeping the records | Consent; keeping the records is the law's |
| Tax | PANs and other tax numbers, invoices, tax deducted | Legal obligation (6(1)(c)) | A use the law requires |
| Sanctions screening | The names of people we pay, matches and decisions | Legal obligation (6(1)(c)) where the law applies, else legitimate interests (6(1)(f)): not paying people it's unlawful to pay | A use the law requires |
| Keeping the service safe | The security log, abuse signals, behaviour samples, strikes and appeals | Legitimate interests (6(1)(f)): everyone's safety on it | Consent, and preventing offences |
| Answering people | Support tickets, privacy requests | Contract (6(1)(b)), and legal obligation (6(1)(c)) for a request the law gives | Consent |
| Telling someone their country opened | An email address on the waitlist | Consent (6(1)(a)), taken back with the link they're given | Consent |

| Law | A request is answered within | What we do |
| --- | --- | --- |
| GDPR (EU and EEA) and UK GDPR | One month | 15 days (`legal.support.response-due`, which can't be set longer) |
| CCPA (California) | 45 days | The same 15 |
| DPDP Act (India) | 90 days at most, for a grievance | The same 15 |
| IT Rules 2021 (India) | Acknowledged in 24 hours, resolved in 15 days, for a grievance | Acknowledged at once by email; the same 15 |

- **A copy of your data:** "Download my data" makes it at once, in JSON, without asking us. That is also the GDPR's portability.
- **Deletion:** done by the person, after a wait of 7 days to change their mind (`legal.erasure.waiting-period`, at most 14). A host's last earnings are paid first. Backups are gone 30 days later.
- **Correction:** the name, country and time zone in Account; an email address by writing to us.
- **Selling or sharing:** never, and no advertising. The Privacy page says so, for California's "Do not sell or share".
- **Cookies and browser storage:** only what the sites need to work (signed in, light or dark, the currency, a form's draft). Nothing tracks, so no law asks for a banner. Page speed and errors are sent without an account or an id (ADR 0036), and the Privacy page says so. Adding anything that isn't needed means a banner first.
- **Where data goes:** the server is in one place, and a renter's files go to the laptop that runs the job. A booking can ask for hosts in the renter's country or in the EU. The transfer terms between countries are the lawyer's before the first country outside India opens.

## Retention rules

Each rule is one scheduled job (`RetentionRule`), idempotent, run daily under an advisory lock, counted (`retention.deleted` by `rule`) and watched (`retention.age` by `rule`, the seconds since it last succeeded; the alert `RetentionStopped` fires when one hasn't succeeded for a day and a half). Periods live under `retention:` and `legal:` in application.yaml.

| Rule | Deletes | Period | Setting |
| --- | --- | --- | --- |
| `security-events` | `identity.security_events` rows older than the period | 365 days, LEGAL(confirm) | `legal.retention.security-events` |
| `personal-data-access` | `identity.personal_data_access` rows older than the period | 365 days, LEGAL(confirm) | `legal.retention.security-events` |
| `exports` | A made export's zip under `exports/`, and the row marked expired | 7 days after it's ready | `privacy.export-keep` |
| `uploads` | An unfinished upload, and a finished one no session has used for the period, with its files; never one a live session uses | A day unfinished; 30 days after last used | `sessions.uploads.pending-ttl`, `ready-ttl` |
| `checkpoints` | A session's checkpoints in storage, and their rows | 7 days after the session ends | `retention.periods.checkpoints` |
| `outputs` | Everything else of a session in storage: outputs and logs | 30 days after the session ends | `retention.periods.outputs` |
| `cli-logins` | Device sign-ins (their device names) | 7 days after they expire | `retention.periods.cli-logins` |
| `invite-codes` | Invite codes never used (their notes) | 30 days after they expire | `retention.periods.invite-codes` |
| `activation-attempts` | Tries at an invite code | A day | `retention.periods.activation-attempts` |
| `admin-code-attempts` | Tries at the admin console's code | A day | `retention.periods.admin-code-attempts` |
| `admin-sessions` | Ended admin console sessions | A day after they end | `retention.periods.admin-sessions` |
| `phone-code-requests` | The hashes of each SMS code asked for (ADR 0068) | 2 days | `retention.periods.phone-code-requests` |
| `passkey-challenges` | A person's passkey challenges | A day after they expire | `retention.periods.passkey-challenges` |
| `passkey-proofs` | Passkey taps that made a sign-in fresh | A day | `retention.periods.passkey-proofs` |
| `way-in-permits` | Leave to change a way in | A day after it ends | `retention.periods.way-in-permits` |
| `host-links` | Links to add a machine (Windows' computer name) | 7 days after they expire | `retention.periods.host-links` |
| `install-events` | Setup's measurements | A year | `retention.periods.install-events` |
| `self-test-results` | Whether each self-test passed, once the host score is done with it | 60 days | `retention.periods.self-test-results` |
| `self-test-runs` | The self-tests asked for in the web app | 30 days | `retention.periods.self-test-runs` |
| `agent-commands` | Messages to agents once delivered or given up on (a StartSession's parameters and input links) | 30 days | `retention.periods.agent-commands` |
| `presence-changes` | Each machine's presence changes: online, offline or unknown, with when (ADR 0056) | 90 days | `retention.periods.presence-changes` |
| `offers` | How each session was matched (a GPU's uuid) | A year | `retention.periods.offers` |
| `notifications` | What each person was told, once any email of it is sent | A year | `retention.periods.notifications` |
| `event-publications` | Durable events between modules, once delivered | 7 days | `retention.periods.event-publications` |
| `idempotency-keys` | Every module's finished Idempotency-Key records (their response bodies) | When each expires (a day) | `IdempotentRequests` |
| `support-tickets` | Resolved support tickets, with their messages | A year after resolved, LEGAL(confirm) | `legal.retention.support-tickets` |
| `message-threads` | A conversation between a renter and a host, with everything in it and its reports | 2 years after its last message, LEGAL(confirm) | `retention.periods.message-threads` |
| `behaviour-samples` | What each job did each minute (`trust.behavior_samples`) | 90 days, LEGAL(confirm) | `legal.retention.behaviour` |
| `abuse-reviews` | A settled review item with its signals and notes | A year after it was settled, LEGAL(confirm) | `legal.retention.abuse-reviews` |
| `reconciliation-runs` | The nightly wallet check's results but the latest (mismatches name a person by id) | A year | `retention.periods.reconciliation-runs` |
| `topup-failures` | Failed payments kept for the pause after too many (ADR 0039) | 30 days | `retention.periods.topup-failures` |
| `registry-tokens` | A private registry's sealed token (ADR 0042) | 30 days after it was last used, LEGAL(confirm) | `legal.retention.registry-tokens` |
| `images` | A renter's own image and its check | 180 days after it was last booked or checked | `retention.periods.images` |
| `image-scans` | What a check found for a digest, with its files' hashes, once no renter's image names it | 30 days | `retention.periods.image-scans` |

Not deleted yet, by decision (ADR 0037): money records and the audit log (`legal.retention.money-records` and `legal.retention.audit-log`, 8 years, LEGAL(confirm)): both are append-only by design, and the first of them reaches its period in 2034; how to delete them then, keeping the ledger balanced and the log trustworthy, is a later decision. Backups delete themselves after `legal.retention.backups` (`ops/backup/`). Valkey's keys expire on their own.
