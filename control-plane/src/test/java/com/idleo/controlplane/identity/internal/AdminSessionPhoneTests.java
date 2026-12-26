package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CurrentUser;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

/** The console never starts a session from a sign-in by phone code (ADR 0068), whatever second factor comes with it. */
class AdminSessionPhoneTests {

    @Test
    void aSignInByPhoneCodeStartsNoConsoleSession() {
        var secondFactor = mock(AdminSecondFactor.class);
        var sessions = mock(AdminSessions.class);
        var controller = new AdminSessionController(
                secondFactor,
                sessions,
                mock(AdminPermissions.class),
                mock(AdminPasskeys.class),
                mock(AdminProperties.class),
                Clock.systemUTC(),
                mock(Passwords.class));
        var now = Instant.now();
        var token = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("someone")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(3600))
                .claim("firebase", Map.of("sign_in_provider", WaysIn.PHONE))
                .build();
        var admin = new CurrentUser(UUID.randomUUID());
        var signedIn = IdentityAuthenticationToken.allowed(
                admin, SignInAuthenticationConverter.signInMethods(token), UUID.randomUUID(), now);

        assertThatThrownBy(() -> controller.start(
                        admin, signedIn, new AdminSessionController.AdminSessionRequest("123456", null, null)))
                .isInstanceOfSatisfying(ApiProblem.class, problem -> {
                    assertThat(problem.problem()).isEqualTo(Problem.ACCESS_DENIED);
                    assertThat(problem.detail()).contains("not a phone code");
                });
        verifyNoInteractions(secondFactor, sessions);

        // Confirming a new authenticator starts a session too: never from a phone code either.
        assertThatThrownBy(() ->
                        controller.confirm(admin, signedIn, new AdminSessionController.AdminCodeRequest("123456")))
                .isInstanceOfSatisfying(ApiProblem.class, problem -> {
                    assertThat(problem.problem()).isEqualTo(Problem.ACCESS_DENIED);
                    assertThat(problem.detail()).contains("not a phone code");
                });
        verifyNoInteractions(secondFactor, sessions);
    }
}
