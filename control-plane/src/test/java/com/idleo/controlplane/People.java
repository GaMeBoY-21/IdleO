package com.idleo.controlplane;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * A person with something in every table the personal data map can find them in (ADR 0037), each value carrying
 * their marker, so a test can tell whose data is whose: an export must hold all of one person's and none of another's,
 * and erasure must leave of them only what the map says it keeps. Written straight into the tables where the real path
 * needs an agent, and through the API where it's quick (the account, the Terms, a key, credit).
 */
public final class People {

    private static final tools.jackson.databind.json.JsonMapper JSON =
            tools.jackson.databind.json.JsonMapper.builder().build();

    private static final com.fasterxml.uuid.impl.TimeBasedEpochGenerator IDS =
            com.fasterxml.uuid.Generators.timeBasedEpochGenerator();

    private People() {}

    /** One made person: how to call as them, their marker and address, and their ids for the map's conditions. */
    public record Made(
            TestUsers.TestUser user, String subject, String marker, String email, PersonalDataMap.Person ids) {

        /** A bearer header for them, signed in at the provider at {@code signedIn}. */
        public String signedInAt(Instant signedIn) {
            return TestUsers.bearer(subject, email, signedIn, Duration.ofDays(30));
        }
    }

    public static S3Client storage(Environment environment) {
        return S3Client.builder()
                .endpointOverride(URI.create(environment.getRequiredProperty("sessions.storage.endpoint")))
                .region(Region.of(environment.getRequiredProperty("sessions.storage.region")))
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        environment.getRequiredProperty("sessions.storage.access-key-id"),
                        environment.getRequiredProperty("sessions.storage.secret-access-key"))))
                .build();
    }

    public static Made make(MockMvc mvc, JdbcTemplate jdbc, Environment environment, MutableClock clock, String marker)
            throws Exception {
        var email = marker + "@example.com";
        var subject = UUID.randomUUID().toString();
        var user = TestUsers.signUpAs(mvc, subject, email, Duration.ofDays(30));
        var me = user.id();
        var now = clock.instant();
        var bucket = environment.getRequiredProperty("sessions.storage.bucket");

        // Identity: the Terms, a key through the API; a device sign-in, an invite code, a try, an admin's trace.
        mvc.perform(post("/v1/me/notices")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(notices(environment)))
                .andExpect(status().isOk());
        mvc.perform(post("/v1/api-keys")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + marker + " laptop\",\"scope\":\"full\"}"))
                .andExpect(status().isCreated());
        jdbc.update(
                "insert into identity.personal_data_access (id, admin_id, subject_user_id, field, record_id, reason, at)"
                        + " values (?, ?, ?, 'email', ?, ?, ?)",
                IDS.generate(),
                UUID.randomUUID(),
                me,
                me.toString(),
                marker + " asked for this in a ticket",
                ts(now));
        jdbc.update(
                "insert into identity.cli_logins (id, user_code_hash, poll_token_hash, device_name, created_at,"
                        + " expires_at, approved_by, approved_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                IDS.generate(),
                random32(),
                random32(),
                marker + " desktop",
                ts(now),
                ts(now.plusSeconds(600)),
                me,
                ts(now));
        jdbc.update(
                "insert into identity.invite_codes (id, code_hash, note, created_by, created_at, used_by, used_at)"
                        + " values (?, ?, ?, 'operator', ?, ?, ?)",
                IDS.generate(),
                random32(),
                "for " + marker,
                ts(now),
                me,
                ts(now));
        jdbc.update(
                "insert into identity.activation_attempts (id, user_id, attempted_at) values (?, ?, ?)",
                IDS.generate(),
                me,
                ts(now));
        // A side this person unlocked with a code of one kind (ADR 0058).
        jdbc.update(
                "insert into identity.user_sides (user_id, side, unlocked_at) values (?, 'renting', ?)", me, ts(now));
        for (var schema : List.of("identity", "hosts", "trust", "messaging")) {
            jdbc.update(
                    "insert into " + schema + ".idempotency_keys (user_id, idempotency_key, request_hash, state,"
                            + " response_status, response_body, locked_at, created_at, expires_at)"
                            + " values (?, ?, ?, 'completed', 201, ?, ?, ?, ?)",
                    me,
                    marker + "-key",
                    random32(),
                    "{\"name\":\"" + marker + "\"}",
                    ts(now),
                    ts(now),
                    ts(now.plus(Duration.ofDays(1))));
        }
        jdbc.update(
                "insert into identity.admins (user_id, granted_by, granted_at) values (?, 'operator', ?)", me, ts(now));
        jdbc.update(
                "insert into identity.admin_recovery_codes (id, user_id, code_hash, created_at) values (?, ?, ?, ?)",
                IDS.generate(),
                me,
                random32(),
                ts(now));
        jdbc.update(
                "insert into identity.admin_code_attempts (id, user_id, succeeded, attempted_at) values (?, ?, false, ?)",
                IDS.generate(),
                me,
                ts(now));
        // Their passkey for a fresh sign-in, its challenge and proof, and a permit to change a way in (ADR 0068).
        jdbc.update(
                "insert into identity.user_passkeys (id, user_id, name, credential_id, public_key, signature_count,"
                        + " uv_initialized, backup_eligible, backup_state, transports, attestation_object,"
                        + " client_data_json, created_at) values (?, ?, 'laptop', ?, ?, 0, true, false, false,"
                        + " '{internal}', ?, ?, ?)",
                IDS.generate(),
                me,
                random32(),
                random32(),
                random32(),
                random32(),
                ts(now));
        jdbc.update(
                "insert into identity.user_passkey_challenges (id, user_id, kind, challenge, expires_at)"
                        + " values (?, ?, 'assert', ?, ?)",
                IDS.generate(),
                me,
                random32(),
                ts(now.plus(Duration.ofMinutes(5))));
        jdbc.update(
                "insert into identity.passkey_proofs (user_id, signed_in_at, proved_at) values (?, ?, ?)",
                me,
                ts(now),
                ts(now));
        jdbc.update(
                "insert into identity.way_in_permits (user_id, way, until) values (?, 'email', ?)",
                me,
                ts(now.plus(Duration.ofMinutes(5))));
        var identity =
                jdbc.queryForObject("select id from identity.external_identities where user_id = ?", UUID.class, me);
        jdbc.update(
                "insert into identity.admin_sessions (id, user_id, identity_id, token_hash, created_at, expires_at,"
                        + " ends_by) values (?, ?, ?, ?, ?, ?, ?)",
                IDS.generate(),
                me,
                identity,
                random32(),
                ts(now),
                ts(now.plusSeconds(1800)),
                ts(now.plusSeconds(3600)));

        // Hosting: a removed machine (a busy one would stop the erasure), its GPU, price, history, link and setup.
        var host = IDS.generate();
        var install = IDS.generate();
        jdbc.update(
                "insert into hosts.hosts (id, owner_user_id, name, status, created_at, updated_at, version, os,"
                        + " agent_version, removed_at) values (?, ?, ?, 'removed', ?, ?, 0, 'windows', '0.1.0', ?)",
                host,
                me,
                marker + "'s gaming PC",
                ts(now),
                ts(now),
                ts(now));
        jdbc.update(
                "insert into hosts.host_gpus (host_id, gpu_uuid, model, vram_mb, compute_capability, first_seen_at,"
                        + " last_reported_at)"
                        + " values (?, ?, 'NVIDIA GeForce RTX 4060 Laptop GPU', 8188, '8.9', ?, ?)",
                host,
                "GPU-" + marker,
                ts(now),
                ts(now));
        jdbc.update(
                "insert into hosts.price_listings (host_id, workload_type, price_paise_per_min, created_at, updated_at)"
                        + " values (?, 'batch', 12, ?, ?)",
                host,
                ts(now),
                ts(now));
        jdbc.update(
                "insert into hosts.status_changes (id, host_id, from_status, to_status, reason, changed_by, created_at)"
                        + " values (?, ?, 'active', 'removed', 'removed by its owner', ?, ?)",
                IDS.generate(),
                host,
                "owner " + me,
                ts(now));
        jdbc.update(
                "insert into hosts.host_links (id, poll_token_hash, machine_name, os, agent_version, gpus, created_at,"
                        + " expires_at, approved_by, approved_at, host_id, install_id)"
                        + " values (?, ?, ?, 'windows', '0.1.0', cast(? as jsonb), ?, ?, ?, ?, ?, ?)",
                IDS.generate(),
                random32(),
                marker.toUpperCase(Locale.ROOT) + "-PC",
                "[]",
                ts(now),
                ts(now.plusSeconds(600)),
                me,
                ts(now),
                host,
                install);
        jdbc.update(
                "insert into hosts.install_events (id, install_id, step, outcome, at, received_at)"
                        + " values (?, ?, 'listed', 'passed', ?, ?)",
                IDS.generate(),
                install,
                ts(now),
                ts(now));
        jdbc.update(
                "insert into hosts.self_tests (host_id, passed, distro_version, checks, reported_at)"
                        + " values (?, true, '0.1.1', cast('[]' as jsonb), ?)",
                host,
                ts(now));
        // What the laptop is and how fast it is, a wish for a free GPU, and a pair sent to the abuse queue (ADR 0087).
        jdbc.update(
                "insert into hosts.machines (host_id, cpu_name, cpu_cores, memory_mb, disk_mb, reported_at)"
                        + " values (?, ?, 16, 32000, 1000000, ?) on conflict do nothing",
                host,
                "Ryzen of " + marker,
                ts(now));
        // It failed one of our test jobs (ADR 0093): no new job, and its earnings wait.
        jdbc.update("insert into hosts.host_checks (host_id, state, since) values (?, 'stopped', ?)", host, ts(now));
        jdbc.update(
                "insert into billing.host_payout_holds (ref_id, host_id, held_at) values (?, ?, ?)",
                IDS.generate(),
                host,
                ts(now));
        jdbc.update("insert into trust.test_turns (host_id, next_at) values (?, ?)", host, ts(now));
        jdbc.update(
                "insert into trust.test_jobs (id, host_id, before_opening, seed, size, blocks, threshold, limit_seconds,"
                        + " max_spend, currency, state, created_at, ended_at) values (?, ?, false, 1, 64, 32, 1, 180, 100,"
                        + " 'INR', 'failed', ?, ?)",
                IDS.generate(),
                host,
                ts(now),
                ts(now));
        jdbc.update(
                "insert into hosts.gpu_speeds (host_id, gpu_uuid, gflops, method, seconds, measured_at, state)"
                        + " values (?, ?, 9000, 1, 60, ?, 'shown')",
                host,
                "GPU-" + marker,
                ts(now));
        jdbc.update(
                "insert into scheduling.gpu_waits (user_id, vram_mb, max_price_per_hour, currency, asked_at)"
                        + " values (?, 8000, 1000, 'INR', ?)",
                me,
                ts(now));
        jdbc.update(
                "insert into trust.paired_rentals (renter_id, owner_id, raised_at) values (?, ?, ?)",
                me,
                IDS.generate(),
                ts(now));
        jdbc.update(
                "insert into hosts.update_results (host_id, version, outcome, detail, reported_at)"
                        + " values (?, '0.1.0', 'installed', '', ?)",
                host,
                ts(now));
        // When the machine was online (ADR 0056): one stream that opened and closed.
        jdbc.update(
                "insert into agentgateway.presence_changes (id, host_id, state, at) values (?, ?, 'online', ?),"
                        + " (?, ?, 'offline', ?)",
                UUID.randomUUID(),
                host,
                ts(now),
                UUID.randomUUID(),
                host,
                ts(now));
        jdbc.update(
                "insert into agentgateway.presence_states (host_id, state, since) values (?, 'offline', ?)",
                host,
                ts(now));
        jdbc.update(
                "insert into hosts.gpu_health (host_id, gpu_uuid, measured_at, first_minute_gflops, steady_gflops,"
                        + " method, seconds, start_temp_c, max_temp_c, first_clock_mhz, steady_clock_mhz,"
                        + " driver_version, verdict) values (?, 'GPU-1', ?, 900, 850, 2, 600, 40, 80, 1800, 1700,"
                        + " '560.94', 'healthy')",
                host,
                ts(now));
        jdbc.update(
                "insert into agentgateway.health_days (host_id, day, minutes_online, minutes_hot, times_offline,"
                        + " sessions_lost, self_tests_passed, self_tests_failed) values (?, ?, 60, 0, 1, 0, 1, 0)",
                host,
                java.sql.Date.valueOf(java.time.LocalDate.ofInstant(now, java.time.ZoneOffset.UTC)));
        jdbc.update(
                "insert into billing.electricity_prices (user_id, paise_per_kwh, currency, updated_at)"
                        + " values (?, 800, 'INR', ?)",
                me,
                ts(now));
        jdbc.update(
                "insert into hosts.enrolment_codes (host_id, code_hash, expires_at, created_at) values (?, ?, ?, ?)",
                host,
                random32(),
                ts(now.plusSeconds(600)),
                ts(now));

        // A finished session on their own machine, with its upload, inputs, timeline, attempt, and objects in storage.
        var upload = IDS.generate();
        var uploadKey = "uploads/" + upload + "/files/" + marker + "-data.jsonl";
        jdbc.update(
                "insert into sessions.uploads (id, user_id, name, size_bytes, part_size_bytes, status, idempotency_key,"
                        + " request_hash, created_at, completed_at, expires_at, version, file_count, last_used_at)"
                        + " values (?, ?, ?, 5, 67108864, 'ready', ?, 'hash', ?, ?, ?, 0, 1, ?)",
                upload,
                me,
                marker + "-data.jsonl",
                "upload-" + upload,
                ts(now),
                ts(now),
                ts(now.plus(Duration.ofDays(30))),
                ts(now));
        jdbc.update(
                "insert into sessions.upload_files (upload_id, path, stored_path, size_bytes, object_key, completed_at)"
                        + " values (?, ?, ?, 5, ?, ?)",
                upload,
                marker + "-data.jsonl",
                marker + "-data.jsonl",
                uploadKey,
                ts(now));
        // One still going up in pieces (ADR 0104), one of its two there.
        var unfinished = IDS.generate();
        var pieceKey = "uploads/" + unfinished + "/pieces/" + marker + "-model.bin/00001";
        jdbc.update(
                "insert into sessions.uploads (id, user_id, name, size_bytes, part_size_bytes, status, idempotency_key,"
                        + " request_hash, created_at, expires_at, version, file_count, piece_bytes)"
                        + " values (?, ?, ?, 10, 67108864, 'pending', ?, 'hash', ?, ?, 0, 1, 5)",
                unfinished,
                me,
                marker + "-model.bin",
                "upload-" + unfinished,
                ts(now),
                ts(now.plus(Duration.ofDays(1))));
        jdbc.update(
                "insert into sessions.upload_files (upload_id, path, stored_path, size_bytes, object_key)"
                        + " values (?, ?, ?, 10, ?)",
                unfinished,
                marker + "-model.bin",
                marker + "-model.bin",
                "uploads/" + unfinished + "/files/" + marker + "-model.bin");
        jdbc.update(
                "insert into sessions.upload_pieces (upload_id, stored_path, number, original_bytes, stored_bytes,"
                        + " sha256, encoding, arrived_at) values (?, ?, 1, 5, 5, ?, 'plain', ?)",
                unfinished,
                marker + "-model.bin",
                random32(),
                ts(now));
        var session = IDS.generate();
        jdbc.update(
                "insert into sessions.sessions (id, renter_id, host_id, type, state, attempt, template_id,"
                        + " image_digest, vram_needed_mb, max_price_paise_per_min, price_paise_per_min, max_spend_paise,"
                        + " max_runtime_seconds, idempotency_key, request_hash, state_changed_at, version, created_at,"
                        + " started_at, params, presets) values (?, ?, ?, 'batch', 'COMPLETED', 1, 'echo-input',"
                        + " 'image@sha256:1', 1024, 20, 12, 1000, 600, ?, 'hash', ?, 0, ?, ?, cast(? as jsonb),"
                        + " cast(? as jsonb))",
                session,
                me,
                host,
                marker + "-booking",
                ts(now),
                ts(now),
                ts(now),
                "{\"note\":\"" + marker + "\"}",
                "{\"size\":\"" + marker + "\"}");
        jdbc.update(
                "insert into sessions.session_inputs (session_id, name, upload_id) values (?, 'data', ?)",
                session,
                upload);
        jdbc.update(
                "insert into sessions.session_events (id, session_id, from_state, to_state, reason, at)"
                        + " values (?, ?, 'RUNNING', 'COMPLETED', 'exited', ?)",
                IDS.generate(),
                session,
                ts(now));
        jdbc.update(
                "insert into sessions.attempts (session_id, attempt, host_id, gpu_uuids, command_id, minute_index_base,"
                        + " created_at, price_paise_per_min) values (?, 1, ?, ?, ?, 0, ?, 12)",
                session,
                host,
                new String[] {"GPU-" + marker},
                IDS.generate(),
                ts(now));
        jdbc.update(
                "insert into sessions.lease_coverage (id, session_id, attempt, covered_from, covered_until)"
                        + " values (?, ?, 1, ?, ?)",
                IDS.generate(),
                session,
                ts(now),
                ts(now.plusSeconds(60)));
        var checkpointKey = "sessions/" + session + "/attempt-1/checkpoints/00000001/state.bin";
        jdbc.update(
                "insert into sessions.checkpoints (id, session_id, attempt, object_key, step, created_at, completed_at)"
                        + " values (?, ?, 1, ?, 1, ?, ?)",
                IDS.generate(),
                session,
                checkpointKey,
                ts(now),
                ts(now));
        try (var s3 = storage(environment)) {
            for (var key : List.of(
                    uploadKey,
                    pieceKey,
                    checkpointKey,
                    "sessions/" + session + "/attempt-1/outputs/" + marker + "-result.json",
                    "sessions/" + session + "/attempt-1/logs/00000000.log",
                    "speedtest/" + host + "/probe")) {
                s3.putObject(request -> request.bucket(bucket).key(key), RequestBody.fromString(marker));
            }
        }
        jdbc.update(
                "insert into agentgateway.agent_commands (id, host_id, session_id, type, payload, message_id,"
                        + " requires_ack, status, created_at) values (?, ?, ?, 'start_session', ?, ?, true, 'acked', ?)",
                IDS.generate(),
                host,
                session,
                marker.getBytes(StandardCharsets.UTF_8),
                IDS.generate(),
                ts(now));
        jdbc.update(
                "insert into scheduling.offers (id, session_id, host_id, attempt_number, status, expires_at,"
                        + " created_at, session_attempt, gpu_uuid) values (?, ?, ?, 1, 'accepted', ?, ?, 1, ?)",
                IDS.generate(),
                session,
                host,
                ts(now),
                ts(now),
                "GPU-" + marker);

        // The console: a note and a tag about them.
        jdbc.update(
                "insert into console.notes (id, subject_kind, subject_id, subject_user_id, author_id, body, created_at)"
                        + " values (?, 'user', ?, ?, ?, ?, ?)",
                UUID.randomUUID(),
                me,
                me,
                UUID.randomUUID(),
                "A note about " + marker,
                ts(now));
        jdbc.update(
                "insert into console.tag_assignments (subject_kind, subject_id, tag_id, subject_user_id, added_by, added_at)"
                        + " values ('user', ?, 'partner', ?, ?, ?)",
                me,
                me,
                UUID.randomUUID(),
                ts(now));

        // Metering and money: the session's record of minutes, and credit given through the console.
        jdbc.update(
                "insert into metering.metered_sessions (session_id, renter_id, started_at, max_spend_paise,"
                        + " created_at, next_window_at, ended_at, closed_at) values (?, ?, ?, 1000, ?, ?, ?, ?)",
                session,
                me,
                ts(now),
                ts(now),
                ts(now),
                ts(now),
                ts(now));
        jdbc.update("insert into metering.metered_attempts (session_id, attempt) values (?, 1)", session);
        jdbc.update(
                "insert into metering.usage_minutes (session_id, minute_index, minute_at) values (?, 0, ?)",
                session,
                ts(now));
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        mvc.perform(admin.as(post("/admin/v1/credit-grants")
                        .header("Idempotency-Key", "grant-" + marker + "-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + me + "\",\"paise\":2500,\"reason\":\"pilot welcome credit\"}")))
                .andExpect(status().isCreated());

        // Money in (ADR 0039): billing details for a business, and a top-up whose payment failed, through the fake
        // Razorpay.
        mvc.perform(put("/v1/wallet/billing-details")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stateCode\":\"29\",\"gstin\":\"29AAGCB7383J1Z4\",\"businessName\":\"Studio "
                                + marker + "\"}"))
                .andExpect(status().isOk());
        // Money out (ADR 0040): a PAN, and a UPI ID checked through the fake RazorpayX.
        mvc.perform(put("/v1/payout-details/pan")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pan\":\"ABCPE4321F\",\"name\":\"Payee Person\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/v1/payout-details/upi-checks")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", "upi-" + marker)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vpa\":\"" + marker.replaceAll("[^A-Za-z0-9.-]", "") + "@okicici\"}"))
                .andExpect(status().isCreated());
        // A payout to it that failed, and earnings given up in writing: the payouts and the person's own words.
        var method = jdbc.queryForObject("select id from payouts.methods where user_id = ?", UUID.class, me);
        jdbc.update(
                "insert into payouts.payouts (id, user_id, kind, method_id, fund_account_id, gross_paise, tds_paise,"
                        + " fee_paise, net_paise, tds_section, tds_basis_points, financial_year, status, created_at,"
                        + " updated_at) values (?, ?, 'weekly', ?, 'fa_fixture', 1000, 0, 0, 1000, '194-O', 10,"
                        + " '2026-27', 'failed', ?, ?)",
                IDS.generate(),
                me,
                method,
                ts(now),
                ts(now));
        // Cleared, so nothing of theirs is held.
        jdbc.update(
                "insert into markets.sanctions_matches (id, user_id, list, entry_ref, listed_name, name_key, state,"
                        + " found_at, decided_at, decided_by, reason)"
                        + " values (?, ?, 'un', ?, ?, ?, 'cleared', ?, ?, 'operator', 'someone else of the same name')",
                IDS.generate(),
                me,
                "ref-" + marker,
                marker + " listed",
                marker + " listed",
                ts(now),
                ts(now));
        jdbc.update(
                "insert into payouts.forfeits (id, user_id, amount_paise, statement, created_at) values (?, ?, 1, ?, ?)",
                IDS.generate(),
                me,
                "I give up my earnings, " + marker,
                ts(now));
        var razorpay = TestRazorpayConfiguration.RAZORPAY;
        var paidTopUp = JSON.readTree(mvc.perform(post("/v1/wallet/topups")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", "topup-" + marker)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":10000}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
        var paid = razorpay.pay(paidTopUp.get("orderId").asString(), "card");
        var captured = razorpay.event("payment.captured", paid.paymentId());
        mvc.perform(post("/v1/payments/razorpay/webhook")
                        .header("X-Razorpay-Signature", captured.signature())
                        .header("x-razorpay-event-id", captured.eventId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(captured.body()))
                .andExpect(status().isOk());
        // Some of it asked back: a money ticket opens, and the request waits for an admin.
        mvc.perform(post("/v1/wallet/refund-requests")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":2000,\"note\":\"I bought too much, " + marker + "\"}"))
                .andExpect(status().isCreated());
        // A chargeback on the payment, raised and won: the frozen credit came back.
        var disputeId = "disp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        for (var event : List.of("payment.dispute.created", "payment.dispute.won")) {
            var dispute = razorpay.disputeEvent(
                    event, disputeId, paid.paymentId(), 1_500, Instant.parse("2026-12-01T18:30:00Z"));
            mvc.perform(post("/v1/payments/razorpay/webhook")
                            .header("X-Razorpay-Signature", dispute.signature())
                            .header("x-razorpay-event-id", dispute.eventId())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(dispute.body()))
                    .andExpect(status().isOk());
        }
        var failedTopUp = JSON.readTree(mvc.perform(post("/v1/wallet/topups")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", "topup-failed-" + marker)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":6000}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
        var failure = razorpay.event(
                "payment.failed", razorpay.fail(failedTopUp.get("orderId").asString(), "upi"));
        mvc.perform(post("/v1/payments/razorpay/webhook")
                        .header("X-Razorpay-Signature", failure.signature())
                        .header("x-razorpay-event-id", failure.eventId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(failure.body()))
                .andExpect(status().isOk());

        // A secret for their jobs (ADR 0088), saved as they would.
        mvc.perform(put("/v1/secrets/" + marker.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_") + "_TOKEN")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"a made-up token of " + marker + "\"}"))
                .andExpect(status().isOk());

        // Trust: a rating with a comment, and a report answered.
        jdbc.update(
                "insert into trust.ended_sessions (session_id, renter_id, host_id, state, started_at, ended_at,"
                        + " recorded_at) values (?, ?, ?, 'COMPLETED', ?, ?, ?)",
                session,
                me,
                host,
                ts(now),
                ts(now),
                ts(now));
        jdbc.update(
                "insert into trust.ratings (session_id, renter_id, host_id, stars, comment, rated_at, changed_at)"
                        + " values (?, ?, ?, 4, ?, ?, ?)",
                session,
                me,
                host,
                "fast, thanks " + marker,
                ts(now),
                ts(now));
        jdbc.update(
                "insert into trust.rating_tags (session_id, tag, tagged_at) values (?, 'fast', ?)", session, ts(now));
        jdbc.update(
                "insert into trust.rating_dismissals (session_id, renter_id, dismissed_at) values (?, ?, ?)",
                session,
                me,
                ts(now));
        jdbc.update(
                "insert into trust.rating_reminders (session_id, renter_id, sent_at) values (?, ?, ?)",
                session,
                me,
                ts(now));
        jdbc.update(
                "insert into trust.disputes (id, session_id, renter_id, reason, details, state, created_at,"
                        + " resolution_reason, resolved_by, resolved_at)"
                        + " values (?, ?, ?, 'slow', ?, 'not_refunded', ?, 'it ran at full speed', 'admin', ?)",
                IDS.generate(),
                session,
                me,
                "slow for " + marker,
                ts(now),
                ts(now));

        // Trust, ADR 0038: a review of software no renter may run, settled, with a signal, an admin's note and a minute
        // of
        // what the job did.
        // A warning from the ladder (ADR 0053), and the person's appeal of it.
        var step = IDS.generate();
        jdbc.update(
                "insert into trust.enforcements (id, user_id, role, step, template_id, strike_expires_at, state, reason,"
                        + " enforced_by, created_at) values (?, ?, 'renter', 'warn', 'renter-warn',"
                        + " cast(? as timestamptz) + interval '180 days', 'active', 'what the job did', ?, ?)",
                step,
                me,
                TestTime.sqlNow(),
                IDS.generate(),
                TestTime.sqlNow());
        jdbc.update(
                "insert into trust.appeals (id, enforcement_id, user_id, body, state, created_at)"
                        + " values (?, ?, ?, 'It was not what it looked like', 'open', ?)",
                IDS.generate(),
                step,
                me,
                TestTime.sqlNow());
        var review = IDS.generate();
        jdbc.update(
                "insert into trust.abuse_items (id, session_id, attempt, renter_id, host_id, state, action, banned,"
                        + " created_at, updated_at, resolved_at, resolved_by, resolution)"
                        + " values (?, ?, 1, ?, ?, 'cleared', 'stopped', false, ?, ?, ?, ?, ?)",
                review,
                session,
                me,
                host,
                ts(now),
                ts(now),
                ts(now),
                IDS.generate(),
                "a false alarm for " + marker);
        jdbc.update(
                "insert into trust.abuse_signals (id, item_id, kind, detail, sha256, count, stopped, at)"
                        + " values (?, ?, 'process_name', 'xmrig', '', 0, false, ?)",
                IDS.generate(),
                review,
                ts(now));
        jdbc.update(
                "insert into trust.abuse_notes (id, item_id, author_id, note, at) values (?, ?, ?, ?, ?)",
                IDS.generate(),
                review,
                IDS.generate(),
                "it was a test script for " + marker,
                ts(now));
        jdbc.update(
                "insert into trust.behavior_samples (session_id, attempt, minute_index, host_id, util_pct, memory_pct,"
                        + " pcie_kb_s, net_out, net_in, printed, conn_drops, at)"
                        + " values (?, 1, 0, ?, 97, 4, 120, 600, 900, 3, 0, ?)",
                session,
                host,
                ts(now));

        // What says their job ran (ADR 0093).
        jdbc.update(
                "insert into trust.session_evidence (session_id, attempt, host_id, logs_files, logs_bytes,"
                        + " checkpoints_files, checkpoints_bytes, outputs_files, outputs_bytes, reported_minutes,"
                        + " charged_minutes, idle_minutes, avg_util_pct, looked_at)"
                        + " values (?, 1, ?, 2, 900, 0, 0, 1, 40, 5, 5, 0, 97, ?)",
                session,
                host,
                ts(now));

        // Images (ADR 0042): a private image of theirs, checked, with its registry login (the token sealed) and its
        // scan.
        var login = IDS.generate();
        jdbc.update(
                "insert into images.registry_logins (id, user_id, registry, username, sealed_token, created_at,"
                        + " last_used_at) values (?, ?, 'ghcr.io', ?, ?, ?, ?)",
                login,
                me,
                marker,
                random32(),
                ts(now),
                ts(now));
        var digest = "sha256:" + java.util.HexFormat.of().formatHex(random32());
        jdbc.update(
                "insert into images.scans (digest, compressed_bytes, unpacked_bytes, layers, entrypoint, cmd, has_shell,"
                        + " critical, high, medium, low, vulnerabilities, secrets, trivy_version, checked_at)"
                        + " values (?, 1000, 3000, 1, '[]', '[\"python\"]', true, 0, 0, 0, 0, '[]', '[]', '0.75.0', ?)",
                digest,
                ts(now));
        jdbc.update(
                "insert into images.scan_executables (digest, sha256, path, layer) values (?, ?, 'app/run', 0)",
                digest,
                java.util.HexFormat.of().formatHex(random32()));
        jdbc.update(
                "insert into images.images (id, user_id, reference, registry, repository, login_id, private, digest,"
                        + " state, created_at, updated_at, checked_at) values (?, ?, ?, 'ghcr.io', ?, ?, true, ?, 'ready',"
                        + " ?, ?, ?)",
                IDS.generate(),
                me,
                "ghcr.io/" + marker + "/job:v1",
                marker + "/job",
                login,
                digest,
                ts(now),
                ts(now),
                ts(now));

        // Support: a message, signed in, about their session.
        mvc.perform(post("/v1/support/tickets")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"topic\":\"session\",\"message\":\"My session %s was slow\",\"replyTo\":\"%s\","
                                        .formatted(marker, email)
                                + "\"sessionId\":\"" + session + "\",\"elapsedMs\":5000}"))
                .andExpect(status().isAccepted());
        // With a screenshot and a bug report's details (ADR 0106), as a bug's ticket has.
        jdbc.update(
                "insert into support.attachments (id, ticket_id, message_id, kind, name, content_type, size_bytes,"
                        + " object_key, created_at)"
                        + " select ?, t.id, m.id, 'image', ?, 'image/png', 10, 'support/' || t.id || '/' || m.id, ?"
                        + " from support.tickets t join support.messages m on m.ticket_id = t.id where t.user_id = ?"
                        + " order by t.id, m.id limit 1",
                IDS.generate(),
                marker + ".png",
                ts(now),
                me);
        jdbc.update(
                "insert into support.bugs (ticket_id, title, expected, steps, page, severity, state, created_at,"
                        + " updated_at) select t.id, ?, ?, ?, '/sessions/', 'minor', 'new', ?, ?"
                        + " from support.tickets t where t.user_id = ? order by t.id limit 1",
                "Slow " + marker,
                "Faster " + marker,
                "Open it " + marker,
                ts(now),
                ts(now),
                me);

        // Notifications: a message, a choice, and a bounce for their address.
        jdbc.update(
                "insert into notifications.notifications (id, user_id, kind, dedupe_key, title, body, link,"
                        + " created_at, in_app, email_wanted) values (?, ?, 'session-completed', ?, ?, ?, '/', ?, true,"
                        + " false)",
                IDS.generate(),
                me,
                "fixture:" + marker,
                "Done, " + marker,
                "Your session finished.",
                ts(now));
        jdbc.update(
                "insert into notifications.preferences (user_id, kind, email, in_app, updated_at)"
                        + " values (?, 'low-credit', false, true, ?)",
                me,
                ts(now));
        var addressHash = sha256(email.toLowerCase(Locale.ROOT));
        jdbc.update(
                "insert into notifications.email_suppressions (address_hash, reason, event_id, created_at)"
                        + " values (?, 'bounced', ?, ?) on conflict do nothing",
                addressHash,
                "event-" + marker,
                ts(now));

        // Messages, ADR 0078: a conversation with a host they rented from, a line of theirs, where they read to, a
        // block, a
        // digest, a report of it, and a stop on their sending.
        var thread = IDS.generate();
        jdbc.update(
                "insert into messaging.threads (id, renter_id, host_id, opened_at, active_at) values (?, ?, ?, ?, ?)",
                thread,
                me,
                IDS.generate(),
                ts(now),
                ts(now));
        jdbc.update(
                "insert into messaging.thread_sessions (session_id, thread_id, gpu, started_at) values (?, ?, ?, ?)",
                session,
                thread,
                "RTX 4070 Laptop",
                ts(now));
        var line = IDS.generate();
        jdbc.update(
                "insert into messaging.messages (id, thread_id, sender, sender_id, body, session_id, created_at)"
                        + " values (?, ?, 'renter', ?, ?, ?, ?)",
                line,
                thread,
                me,
                "thanks from " + marker,
                session,
                ts(now));
        jdbc.update(
                "insert into messaging.read_positions (thread_id, side, last_read, read_at) values (?, 'renter', ?, ?)",
                thread,
                line,
                ts(now));
        // What a message said before an edit, sealed as the module seals a version (ADR 0082).
        var version = IDS.generate();
        var sealer = new Sealer(
                environment.getRequiredProperty("messaging.seal-key"), "messaging.seal-key", new SecureRandom());
        jdbc.update(
                "insert into messaging.message_versions (id, message_id, thread_id, sender_id, why, body_sealed,"
                        + " replaced_at) values (?, ?, ?, ?, 'edited', ?, ?)",
                version,
                line,
                thread,
                me,
                sealer.seal(
                        "messaging.message_versions/" + thread + "/" + line + "/" + version, "first said by " + marker),
                ts(now));
        jdbc.update(
                "insert into messaging.reactions (message_id, side, thread_id, user_id, emoji, reacted_at)"
                        + " values (?, 'renter', ?, ?, '👍', ?)",
                line,
                thread,
                me,
                ts(now));
        jdbc.update(
                "insert into messaging.removals (message_id, side, thread_id, removed_at) values (?, 'renter', ?, ?)",
                line,
                thread,
                ts(now));
        jdbc.update(
                "insert into messaging.delivered_positions (thread_id, side, last_delivered, delivered_at)"
                        + " values (?, 'renter', ?, ?)",
                thread,
                line,
                ts(now));
        jdbc.update(
                "insert into messaging.seen_marks (thread_id, side, up_to_id, after_id, seen_at)"
                        + " values (?, 'renter', ?, ?, ?)",
                thread,
                line,
                new UUID(0, 0),
                ts(now));
        jdbc.update(
                "insert into messaging.preferences (user_id, seen_ticks, show_online, updated_at) values (?, true, true, ?)",
                me,
                ts(now));
        jdbc.update(
                "insert into messaging.thread_settings (thread_id, side, pinned_at, updated_at)"
                        + " values (?, 'renter', ?, ?)",
                thread,
                ts(now),
                ts(now));
        jdbc.update(
                "insert into messaging.blocks (thread_id, side, blocked_at) values (?, 'renter', ?)", thread, ts(now));
        jdbc.update(
                "insert into messaging.digests (thread_id, side, sent_at) values (?, 'renter', ?)", thread, ts(now));
        jdbc.update(
                "insert into messaging.reports (id, thread_id, message_id, reporter, reporter_id, reason, details,"
                        + " created_at) values (?, ?, ?, 'renter', ?, 'other', ?, ?)",
                IDS.generate(),
                thread,
                line,
                me,
                "reported by " + marker,
                ts(now));
        jdbc.update(
                "insert into messaging.restrictions (user_id, until, reason, restricted_by, restricted_at)"
                        + " values (?, ?, ?, ?, ?)",
                me,
                ts(now.plus(Duration.ofDays(7))),
                "stopped " + marker,
                IDS.generate(),
                ts(now));

        return new Made(
                user,
                subject,
                marker,
                email,
                new PersonalDataMap.Person(
                        me,
                        List.of(session),
                        List.of(host),
                        List.of(upload, unfinished),
                        List.of(install),
                        addressHash));
    }

    private static String notices(Environment environment) {
        return "{\"termsVersion\":\"%s\",\"privacyVersion\":\"%s\",\"ageConfirmed\":true}"
                .formatted(
                        environment.getRequiredProperty("legal.notices.terms-version"),
                        environment.getRequiredProperty("legal.notices.privacy-version"));
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    private static byte[] random32() {
        var bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        return bytes;
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
