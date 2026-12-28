package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Notices;
import com.idleo.controlplane.TestUsers;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** A renter is warned three days before a completed session's outputs are deleted, once a session (ADR 0026). */
@ControlPlaneTest
class OutputsExpiryTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    OutputsExpiry expiry;

    @Autowired
    SessionStorage storage;

    private UUID session(UUID renter, String state, Duration endedAgo) {
        var id = UUID.randomUUID();
        var ended = Timestamp.from(clock.instant().minus(endedAgo));
        jdbc.update(
                "insert into sessions.sessions (id, renter_id, type, state, attempt, template_id, image_digest,"
                        + " vram_needed_mb, max_price_paise_per_min, max_spend_paise, max_runtime_seconds,"
                        + " idempotency_key, request_hash, state_changed_at, version, created_at)"
                        + " values (?, ?, 'batch', ?, 1, 'echo-input', 'image@sha256:1', 1024, 20, 1000, 600, ?, 'h', ?,"
                        + " 0, ?)",
                id,
                renter,
                state,
                "expiry-" + id,
                ended,
                ended);
        return id;
    }

    @Test
    void sessionsDueTogetherAreOneNoticeAndEachIsWarnedAboutOnce() throws Exception {
        var several = TestUsers.signUp(mvc).id();
        session(several, "COMPLETED", Duration.ofHours(27 * 24 + 1));
        session(several, "COMPLETED", Duration.ofHours(26 * 24 + 12));
        var later = session(several, "COMPLETED", Duration.ofDays(20));
        var one = TestUsers.signUp(mvc).id();
        var only = session(one, "COMPLETED", Duration.ofDays(28));
        var none = TestUsers.signUp(mvc).id();
        session(none, "FAILED", Duration.ofDays(28));
        var nothingSaved = session(none, "FAILED", Duration.ofDays(28));
        jdbc.update("update sessions.sessions set started_at = created_at where id = ?", nothingSaved);
        var failed = TestUsers.signUp(mvc).id();
        var saved = session(failed, "FAILED", Duration.ofDays(28));
        jdbc.update("update sessions.sessions set started_at = created_at where id = ?", saved);
        storage.write(StorageLayout.outputsPrefix(saved, 1) + "so-far.csv", new byte[] {1});
        session(none, "COMPLETED", Duration.ofDays(26));
        session(none, "COMPLETED", Duration.ofDays(31));

        assertThat(expiry.warnSome()).isGreaterThanOrEqualTo(2);
        assertThat(expiry.warnSome()).isZero();

        var together = Notices.await(jdbc, several, "outputs-expiring", 1);
        assertThat(together).hasSize(1);
        assertThat(together.getFirst()).containsEntry("link", "/sessions/");
        assertThat(together.getFirst().get("body").toString())
                .startsWith("The outputs of 2 sessions are deleted from ")
                .contains(", 30 days after a session ends.");
        var single = Notices.await(jdbc, one, "outputs-expiring", 1);
        assertThat(single).hasSize(1);
        assertThat(single.getFirst()).containsEntry("link", "/session/?id=" + only + "#outputs");
        assertThat(Notices.of(jdbc, none, "outputs-expiring")).isEmpty();
        assertThat(Notices.await(jdbc, failed, "outputs-expiring", 1))
                .as("a failed job's outputs, where some were saved")
                .hasSize(1);
        assertThat(jdbc.queryForObject(
                        "select outputs_notice_at is null from sessions.sessions where id = ?", Boolean.class, later))
                .as("not due yet")
                .isTrue();
    }
}
