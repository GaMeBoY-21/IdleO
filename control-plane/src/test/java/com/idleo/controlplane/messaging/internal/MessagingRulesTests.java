package com.idleo.controlplane.messaging.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.idleo.controlplane.ApiProblem;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The rules of messages that need no database (ADR 0078): the sides, and the list's cursor. */
class MessagingRulesTests {

    @Test
    void eachSideHasTheOther() {
        assertThat(Party.RENTER.other()).isEqualTo(Party.HOST);
        assertThat(Party.HOST.other()).isEqualTo(Party.RENTER);
        assertThat(Party.of("host")).isEqualTo(Party.HOST);
        assertThat(Party.RENTER.value()).isEqualTo("renter");
    }

    @Test
    void aCursorReadsBackAsWrittenAndAnyOtherIsRefused() {
        var at = Instant.parse("2026-12-14T10:15:30.123456Z");
        var id = UUID.fromString("0193c2a0-0000-7000-8000-000000000001");
        var cursor = Conversations.Cursor.read(Conversations.Cursor.write(at, id));
        assertThat(cursor.at()).isEqualTo(at);
        assertThat(cursor.id()).isEqualTo(id);
        assertThat(Conversations.Cursor.read(null).at()).isAfter(Instant.parse("9000-01-01T00:00:00Z"));
        assertThatThrownBy(() -> Conversations.Cursor.read("not-ours")).isInstanceOf(ApiProblem.class);
    }

    @Test
    void reportsAndTheirOutcomesAreTheTablesOwn() {
        assertThat(MessageReports.REASONS)
                .containsExactlyInAnyOrder("spam", "abuse", "pay_outside", "unsafe_or_illegal", "other");
        assertThat(AdminMessageReportsController.RESOLVED_AS).isSubsetOf(MessageReports.OUTCOMES);
        assertThat(MessageReports.OUTCOMES).contains("warned", "restricted");
    }
}
