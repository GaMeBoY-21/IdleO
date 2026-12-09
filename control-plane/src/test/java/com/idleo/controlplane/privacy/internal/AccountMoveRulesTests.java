package com.idleo.controlplane.privacy.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Moving an email or number off another account (ADR 0068): only an empty one, proven, and never this one. */
class AccountMoveRulesTests {

    private final UUID keep = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void anEmptyAccountTheyProvedIsClosed() {
        assertThat(AccountMoves.judge(keep, other, false, false)).isEqualTo(AccountMoves.Verdict.MOVE);
    }

    @Test
    void anAccountWithHistoryIsNeverClosedByCode() {
        assertThat(AccountMoves.judge(keep, other, false, true))
                .as("bought credit, laptops or payouts")
                .isEqualTo(AccountMoves.Verdict.HAS_HISTORY);
        assertThat(AccountMoves.judge(keep, other, true, false))
                .as("something that stops a deletion: an open session, report or earnings")
                .isEqualTo(AccountMoves.Verdict.HAS_HISTORY);
    }

    @Test
    void withoutProofOrForTheSameAccountNothingHappens() {
        assertThat(AccountMoves.judge(keep, null, false, false)).isEqualTo(AccountMoves.Verdict.NOT_PROVEN);
        assertThat(AccountMoves.judge(keep, keep, false, false)).isEqualTo(AccountMoves.Verdict.NOT_PROVEN);
    }
}
