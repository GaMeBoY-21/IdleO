package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

/** Phone sign-in's rules (ADR 0068), each on its own: no database, no server. */
class SignInRulesTests {

    private static final String ISSUER = "https://securetoken.google.com/idleo";
    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static SignInClaims claims(
            String provider, String email, boolean emailVerified, String phone, Set<WaysIn.Way> ways) {
        return new SignInClaims(ISSUER, "subject", email, emailVerified, null, NOW, NOW, provider, phone, ways);
    }

    @Test
    void aFirstSignInNeedsAVerifiedEmailOrANumberProvenBySms() {
        var none = EnumSet.noneOf(WaysIn.Way.class);
        assertThat(claims("password", "asha@example.com", true, null, none).mayStartAnAccount())
                .isTrue();
        assertThat(claims("phone", null, false, "+919876543210", none).mayStartAnAccount())
                .isTrue();
        assertThat(claims("password", "asha@example.com", false, null, none).mayStartAnAccount())
                .as("an email nobody verified")
                .isFalse();
        assertThat(claims("google.com", null, false, "+919876543210", none).mayStartAnAccount())
                .as("a number on a token that wasn't a phone sign-in proves nothing")
                .isFalse();
        assertThat(claims("phone", null, false, "9876543210", none).mayStartAnAccount())
                .as("not E.164")
                .isFalse();
        assertThat(claims("phone", null, false, null, none).mayStartAnAccount()).isFalse();
    }

    private static Jwt token(Map<String, Object> claims) {
        var builder = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .issuer(ISSUER)
                .audience(java.util.List.of("idleo"))
                .subject("subject")
                .issuedAt(NOW.minusSeconds(5))
                .expiresAt(NOW.plusSeconds(3600))
                .claim("auth_time", NOW.minusSeconds(5).getEpochSecond());
        claims.forEach(builder::claim);
        return builder.build();
    }

    @Test
    void onlyTheProvidersWeTurnedOnAreAccepted() {
        var validator = IdTokenValidators.forIssuer(ISSUER, "idleo", CLOCK);
        for (var provider : Set.of("google.com", "password", "phone")) {
            assertThat(validator
                            .validate(token(Map.of("firebase", Map.of("sign_in_provider", provider))))
                            .hasErrors())
                    .as(provider)
                    .isFalse();
        }
        for (var provider : Set.of("anonymous", "custom", "github.com", "")) {
            assertThat(validator
                            .validate(token(Map.of("firebase", Map.of("sign_in_provider", provider))))
                            .hasErrors())
                    .as(provider)
                    .isTrue();
        }
        assertThat(validator.validate(token(Map.of())).hasErrors())
                .as("no provider at all")
                .isTrue();
    }

    @Test
    void waysInComeFromTheProvidersLinksAndAVerifiedEmail() {
        var linked = token(Map.of(
                "firebase",
                Map.of(
                        "sign_in_provider",
                        "phone",
                        "identities",
                        Map.of("google.com", java.util.List.of("1"), "phone", java.util.List.of("+919876543210"))),
                "email",
                "asha@gmail.com",
                "email_verified",
                true,
                "phone_number",
                "+919876543210"));
        assertThat(WaysIn.of(linked, true, "+919876543210"))
                .containsExactlyInAnyOrder(WaysIn.Way.GOOGLE, WaysIn.Way.EMAIL, WaysIn.Way.PHONE);
        assertThat(WaysIn.of(linked, false, null)).containsExactly(WaysIn.Way.GOOGLE);
    }

    @Test
    void sessionsValidAfterEndsEarlierSignInsAndKeepsTheOneThatSetIt() {
        var line = NOW;
        assertThat(SignInService.endedBy(null, NOW.minusSeconds(60))).isFalse();
        assertThat(SignInService.endedBy(line, NOW.minusSeconds(1))).isTrue();
        assertThat(SignInService.endedBy(line, NOW))
                .as("the sign-in that set it")
                .isFalse();
        assertThat(SignInService.endedBy(line, NOW.plusSeconds(30))).isFalse();
        assertThat(SignInService.endedBy(line, null))
                .as("a sign-in that doesn't say when")
                .isTrue();
    }

    @Test
    void aRecycledNumberIsCheckedOnlyByPhoneAfterLongDisuse() {
        var ninety = Duration.ofDays(90);
        var long_ago = NOW.minus(Duration.ofDays(91));
        assertThat(NumberChecks.needed("phone", long_ago, NOW, ninety, true)).contains(NumberChecks.EMAIL);
        assertThat(NumberChecks.needed("phone", long_ago, NOW, ninety, false)).contains(NumberChecks.SUPPORT);
        assertThat(NumberChecks.needed("phone", NOW.minus(Duration.ofDays(89)), NOW, ninety, true))
                .isEmpty();
        assertThat(NumberChecks.needed("password", long_ago, NOW, ninety, true))
                .as("an email or Google sign-in proves the account's own way in")
                .isEmpty();
        assertThat(NumberChecks.needed("phone", NOW.minus(ninety), NOW, ninety, true))
                .as("exactly 90 days")
                .isPresent();
    }

    @Test
    void aChangeIsToldAsAddedRemovedOrChanged() {
        var before = new WayInFollower.Known(
                "asha@gmail.com", "+919876543210", EnumSet.of(WaysIn.Way.EMAIL, WaysIn.Way.PHONE), NOW);
        assertThat(WayInFollower.changes(
                        before,
                        "asha@gmail.com",
                        "+919876543210",
                        EnumSet.of(WaysIn.Way.EMAIL, WaysIn.Way.PHONE, WaysIn.Way.GOOGLE)))
                .containsExactly(new WayInFollower.Change(WaysIn.Way.GOOGLE, WayInFollower.Kind.ADDED));
        assertThat(WayInFollower.changes(before, "asha@gmail.com", null, EnumSet.of(WaysIn.Way.EMAIL)))
                .containsExactly(new WayInFollower.Change(WaysIn.Way.PHONE, WayInFollower.Kind.REMOVED));
        assertThat(WayInFollower.changes(
                        before, "asha@gmail.com", "+919812345678", EnumSet.of(WaysIn.Way.EMAIL, WaysIn.Way.PHONE)))
                .as("a new number is a change, not a removal and an addition")
                .containsExactly(new WayInFollower.Change(WaysIn.Way.PHONE, WayInFollower.Kind.CHANGED));
        assertThat(WayInFollower.changes(
                        before, "ASHA@gmail.com", "+919876543210", EnumSet.of(WaysIn.Way.EMAIL, WaysIn.Way.PHONE)))
                .as("the same address in other letters")
                .isEmpty();
    }
}
