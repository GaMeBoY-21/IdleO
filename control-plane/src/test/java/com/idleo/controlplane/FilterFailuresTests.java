package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.transaction.CannotCreateTransactionException;

/** Trouble of ours while a request is being signed in is a server error, never "sign in again". */
@ControlPlaneTest
class FilterFailuresTests {

    @Autowired
    FilterFailures filter;

    static RuntimeException[] trouble() {
        return new RuntimeException[] {
            new CannotGetJdbcConnectionException("the primary is gone", new SQLException("refused")),
            new CannotCreateTransactionException("the primary is gone"),
            new AuthenticationServiceException("the provider's keys didn't come")
        };
    }

    @ParameterizedTest
    @MethodSource("trouble")
    void troubleWhileSigningInIsAServerError(RuntimeException trouble) throws Exception {
        var response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest("GET", "/v1/me"), response, (request, answered) -> {
            throw trouble;
        });

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString())
                .contains("/problems/internal-error")
                .doesNotContain("gone", "keys");
    }

    @Test
    void itIsOutsideSpringSecuritysFilters() {
        assertThat(filter.getOrder()).isLessThan(-100).isGreaterThan(Integer.MIN_VALUE + 1);
    }
}
