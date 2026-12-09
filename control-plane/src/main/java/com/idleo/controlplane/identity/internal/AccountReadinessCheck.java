package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.AccountReadiness;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class AccountReadinessCheck implements AccountReadiness {

    private final JdbcClient jdbc;

    AccountReadinessCheck(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void requireForMoney(UUID userId) {
        var standing = jdbc.sql("""
                        select (email is not null and email_verified) as has_email, number_check
                        from identity.users where id = :id
                        """)
                .param("id", userId)
                .query((rs, n) -> new Standing(rs.getBoolean("has_email"), rs.getString("number_check")))
                .single();
        if (NumberChecks.SUPPORT.equals(standing.numberCheck())) {
            throw ApiProblem.of(
                    Problem.ACCOUNT_CHECK_REQUIRED,
                    "Support has to check the account before money moves. Write to us from Help.");
        }
        if (!standing.hasEmail()) {
            throw ApiProblem.of(
                    Problem.EMAIL_REQUIRED,
                    "Add your email in Account and verify it first: receipts and invoices go to it.");
        }
    }

    @Override
    public void requireForWaysIn(UUID userId) {
        var held = jdbc.sql("select exists (select 1 from identity.users where id = :id and number_check = 'support')")
                .param("id", userId)
                .query(Boolean.class)
                .single();
        if (held) {
            throw ApiProblem.of(
                    Problem.ACCOUNT_CHECK_REQUIRED, "Support has to check the account before its ways in change.");
        }
    }

    private record Standing(
            boolean hasEmail,
            @org.jspecify.annotations.Nullable String numberCheck) {}
}
