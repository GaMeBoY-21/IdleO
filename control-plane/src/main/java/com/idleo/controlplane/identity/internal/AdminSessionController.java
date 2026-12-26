package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminRequestContext;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.CurrentUser;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * An admin's second factor and admin session (ADR 0027). Only an admin reaches these, with an ID token; anyone else
 * gets the 404 of a path that doesn't exist. Codes and secrets here are shown once and never stored in the clear.
 */
@RestController
@RequestMapping("/admin/v1")
@ConditionalOnWebApplication
@SecurityRequirement(name = "idToken")
class AdminSessionController {

    private final AdminSecondFactor secondFactor;
    private final AdminSessions sessions;
    private final AdminPermissions permissions;
    private final AdminPasskeys passkeys;
    private final AdminProperties properties;
    private final java.time.Clock clock;
    private final Passwords passwords;

    AdminSessionController(
            AdminSecondFactor secondFactor,
            AdminSessions sessions,
            AdminPermissions permissions,
            AdminPasskeys passkeys,
            AdminProperties properties,
            java.time.Clock clock,
            Passwords passwords) {
        this.passkeys = passkeys;
        this.properties = properties;
        this.clock = clock;
        this.passwords = passwords;
        this.secondFactor = secondFactor;
        this.sessions = sessions;
        this.permissions = permissions;
    }

    /**
     * Where the admin stands: whether their authenticator is set up, and whether the admin session in the header is
     * live, with when it lapses unless used. With a live session it also says what the admin may do, so the console
     * shows only that; the server still judges every call. {@code passkeys} says how many they have, so the sign-in can
     * offer one first.
     */
    record AdminSessionStatus(
            boolean enrolled,
            boolean active,
            @Nullable Instant expiresAt,
            List<String> roles,
            List<String> permissions,
            int passkeys) {}

    /** A new authenticator secret, shown once: as text to type in, and as a link for a QR code. */
    record AdminEnrolment(String secret, String otpauthUri) {}

    /** A 6-digit code from the authenticator app. */
    record AdminCodeRequest(@NotBlank @Size(max = 16) String totp) {}

    /** A passkey's assertion, a code from the authenticator app, or one of the recovery codes; give one. */
    record AdminSessionRequest(
            @Size(max = 16) @Nullable String totp,
            @Size(max = 32) @Nullable String recoveryCode,
            @Valid AdminPasskeyController.@Nullable PasskeyAssertion passkey) {

        AdminSecondFactor.Factor factor() {
            if (java.util.stream.Stream.of(totp, recoveryCode, passkey)
                            .filter(java.util.Objects::nonNull)
                            .count()
                    != 1) {
                throw ApiProblem.invalid(
                        "totp", "Give a passkey, a code from your authenticator or a recovery code; one of them.");
            }
            return new AdminSecondFactor.Factor(totp, recoveryCode, passkey == null ? null : passkey.assertion());
        }
    }

    /** Until when a factor just given counts for sensitive actions. */
    record AdminStepUp(Instant until) {}

    /**
     * An admin session: send {@code token} in the {@code Admin-Session} header with the ID token. It lapses at
     * {@code expiresAt} unless used; each use renews it for 30 minutes.
     */
    record AdminSessionResponse(String token, Instant expiresAt) {}

    /** The admin session, and the ten recovery codes, each usable once instead of a code, shown only now. */
    record AdminEnrolmentConfirmed(String token, Instant expiresAt, List<String> recoveryCodes) {}

    @RequiresPermission(AdminPermission.SELF)
    @GetMapping("/session")
    AdminSessionStatus status(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @Parameter(description = "The admin session's token, if there is one")
                    @RequestHeader(name = AdminSessions.HEADER, required = false)
                    @Nullable
                    String token) {
        var admin = secondFactor.admin(user.id()).orElseThrow(AdminSessionController::notFound);
        var expiry = token == null
                ? null
                : sessions.expiry(user.id(), identity(authentication), token).orElse(null);
        if (expiry == null) {
            return new AdminSessionStatus(
                    admin.enrolled(),
                    false,
                    null,
                    List.of(),
                    List.of(),
                    passkeys.list(user.id()).size());
        }
        return new AdminSessionStatus(
                admin.enrolled(),
                true,
                expiry,
                permissions.rolesOf(user.id()).stream()
                        .map(AdminPermissions.Role::name)
                        .toList(),
                permissions.of(user.id()).stream()
                        .filter(permission -> permission != AdminPermission.SELF)
                        .map(AdminPermission::key)
                        .sorted()
                        .toList(),
                passkeys.list(user.id()).size());
    }

    @RequiresPermission(value = AdminPermission.SELF, unmasked = true)
    @PostMapping("/second-factor")
    @ResponseStatus(HttpStatus.CREATED)
    AdminEnrolment enrol(@AuthenticationPrincipal CurrentUser user) {
        var enrolment = secondFactor
                .enrol(user.id())
                .orElseThrow(() -> ApiProblem.of(
                        Problem.SECOND_FACTOR_EXISTS, "Your authenticator is already set up; sign in with a code."));
        return new AdminEnrolment(enrolment.secret(), enrolment.otpauthUri());
    }

    @RequiresPermission(value = AdminPermission.SELF, unmasked = true)
    @PostMapping("/second-factor/confirm")
    AdminEnrolmentConfirmed confirm(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @Valid @RequestBody AdminCodeRequest request) {
        refuseWeak(user.id(), authentication);
        var accepted = accepted(secondFactor.confirm(user.id(), identity(authentication), request.totp()));
        var session = Objects.requireNonNull(accepted.session());
        return new AdminEnrolmentConfirmed(session.token(), session.expiresAt(), accepted.recoveryCodes());
    }

    @RequiresPermission(value = AdminPermission.SELF, unmasked = true)
    @PostMapping("/session")
    AdminSessionResponse start(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @Valid @RequestBody AdminSessionRequest request) {
        refuseWeak(user.id(), authentication);
        var accepted = accepted(secondFactor.signIn(user.id(), identity(authentication), request.factor()));
        var session = Objects.requireNonNull(accepted.session());
        return new AdminSessionResponse(session.token(), session.expiresAt());
    }

    /**
     * Never a console session from a phone code (ADR 0068) or a password (ADR 0084), whether it starts at sign-in or when a new authenticator is
     * confirmed: these are the weakest ways in, and the console the most powerful place.
     */
    private void refuseWeak(UUID userId, Authentication authentication) {
        if (((IdentityAuthenticationToken) authentication).signInMethods().contains("phone")) {
            throw ApiProblem.of(
                    Problem.ACCESS_DENIED,
                    "The console needs a sign-in with Google or a code to your email, not a phone code.");
        }
        if (passwords.mayHaveSignedIn((IdentityAuthenticationToken) authentication, userId)) {
            throw ApiProblem.of(
                    Problem.ACCESS_DENIED,
                    "The console needs a sign-in with Google or a code to your email, not a password. Sign out, then sign in"
                            + " again.");
        }
    }

    /**
     * Gives this admin session a recent factor, for the sensitive action just refused with {@code step-up-required}:
     * send that request again with the same Idempotency-Key. A wrong factor counts towards the lockout.
     */
    @RequiresPermission(AdminPermission.SELF)
    @PostMapping("/session/step-up")
    AdminStepUp stepUp(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody AdminSessionRequest request) {
        var session = Objects.requireNonNull(AdminRequestContext.adminSession());
        accepted(secondFactor.stepUp(user.id(), session, request.factor()));
        return new AdminStepUp(clock.instant().plus(properties.stepUpWindow()));
    }

    @RequiresPermission(AdminPermission.SELF)
    @DeleteMapping("/session")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void end(
            @AuthenticationPrincipal CurrentUser user,
            @RequestHeader(name = AdminSessions.HEADER, required = false) @Nullable String token) {
        if (token != null) {
            sessions.end(user.id(), token);
        }
    }

    private static AdminSecondFactor.Outcome.Accepted accepted(AdminSecondFactor.Outcome outcome) {
        return switch (outcome) {
            case AdminSecondFactor.Outcome.Accepted accepted -> accepted;
            case AdminSecondFactor.Outcome.Wrong wrong ->
                throw ApiProblem.of(
                        Problem.ADMIN_CODE_INVALID,
                        wrong.locked()
                                ? "That code isn't right. It was the fifth wrong code in 15 minutes, so admin access"
                                        + " is now locked until an operator grants it again."
                                : "That code isn't right, or was already used.");
            case AdminSecondFactor.Outcome.NotNow notNow -> throw ApiProblem.of(notNow.problem(), notNow.why());
        };
    }

    private static UUID identity(Authentication authentication) {
        return ((IdentityAuthenticationToken) authentication)
                .identityId()
                .orElseThrow(AdminSessionController::notFound);
    }

    private static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's nothing at this address.");
    }
}
