package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.FreshSignIn;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import com.idleo.controlplane.identity.SecurityLog;
import com.idleo.controlplane.identity.internal.AdminPasskeyController.CredentialDescriptor;
import com.idleo.controlplane.identity.internal.AdminPasskeyController.PasskeyAssertion;
import com.idleo.controlplane.identity.internal.AdminPasskeyController.PasskeyAssertionOptions;
import com.idleo.controlplane.identity.internal.AdminPasskeyController.PasskeyRegistration;
import com.idleo.controlplane.identity.internal.AdminPasskeyController.PasskeyRegistrationOptions;
import jakarta.validation.Valid;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * A person's own passkeys (ADR 0068), in Account: optional, never a way to sign in. Adding one needs a fresh sign-in; with
 * one, whatever needs a fresh sign-in (payout details, API keys, ways in, deleting the account) takes a passkey tap instead
 * of signing in again ({@code POST /v1/me/passkeys/proofs}). Every value in the WebAuthn exchange is base64url text. All in
 * a browser only: an API key can't make, use or remove one.
 */
@RestController
@RequestMapping("/v1/me/passkeys")
@ConditionalOnWebApplication
class UserPasskeyController {

    /** As long as a fresh sign-in counts everywhere it's asked for (ADR 0037's ten minutes). */
    static final Duration FRESH = Duration.ofMinutes(10);

    private final UserPasskeys passkeys;
    private final FreshSignIn fresh;
    private final SecurityLog security;
    private final JdbcClient jdbc;
    private final Clock clock;

    UserPasskeyController(
            UserPasskeys passkeys, FreshSignIn fresh, SecurityLog security, JdbcClient jdbc, Clock clock) {
        this.passkeys = passkeys;
        this.fresh = fresh;
        this.security = security;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    record UserPasskey(
            UUID id,
            String name,
            Instant createdAt,
            @Nullable Instant lastUsedAt) {

        static UserPasskey of(Passkeys.Passkey passkey) {
            return new UserPasskey(passkey.id(), passkey.name(), passkey.createdAt(), passkey.lastUsedAt());
        }
    }

    record UserPasskeyList(List<UserPasskey> passkeys) {}

    @OpenToWaitingUsers
    @BrowserSignInOnly
    @GetMapping
    UserPasskeyList list(@AuthenticationPrincipal CurrentUser user) {
        return new UserPasskeyList(
                passkeys.list(user.id()).stream().map(UserPasskey::of).toList());
    }

    /** What {@code navigator.credentials.create} needs. 403 {@code fresh-sign-in-required} without a fresh sign-in. */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PostMapping("/registrations")
    PasskeyRegistrationOptions registrationOptions(
            @AuthenticationPrincipal CurrentUser user, Authentication authentication) {
        requireFresh(authentication);
        var registering = passkeys.startRegistration(user.id());
        var options = registering.options();
        return new PasskeyRegistrationOptions(
                registering.challengeId(),
                options.getChallenge().toBase64UrlString(),
                options.getRp().getId(),
                options.getRp().getName(),
                options.getUser().getId().toBase64UrlString(),
                options.getUser().getName(),
                options.getUser().getDisplayName(),
                options.getPubKeyCredParams().stream()
                        .map(parameter -> (int) parameter.getAlg().getValue())
                        .toList(),
                options.getExcludeCredentials().stream()
                        .map(CredentialDescriptor::of)
                        .toList(),
                options.getTimeout().toMillis());
    }

    /** Keeps a new passkey. 400 {@code passkey-not-accepted} when it doesn't check out. */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    UserPasskey register(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @Valid @RequestBody PasskeyRegistration request) {
        requireFresh(authentication);
        var added = passkeys.finishRegistration(
                        user.id(),
                        request.challengeId(),
                        request.name().strip(),
                        request.credentialId(),
                        request.clientDataJson(),
                        request.attestationObject(),
                        request.transports() == null ? List.of() : request.transports())
                .map(UserPasskey::of)
                .orElseThrow(() -> ApiProblem.of(
                        Problem.PASSKEY_NOT_ACCEPTED, "That passkey wasn't accepted. Try making it again."));
        security.record(SecurityLog.Kind.PASSKEY_ADDED, user.id());
        return added;
    }

    /** Removes one of the person's passkeys. It's never a way in, so removing one locks nobody out. */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        if (!passkeys.remove(user.id(), id)) {
            throw ApiProblem.of(Problem.NOT_FOUND, "You have no such passkey.");
        }
        security.record(SecurityLog.Kind.PASSKEY_REMOVED, user.id());
    }

    /** A challenge to sign with one of the person's passkeys. 404 {@code not-found} when they have none. */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PostMapping("/assertions")
    PasskeyAssertionOptions assertionOptions(@AuthenticationPrincipal CurrentUser user) {
        var asserting = passkeys.startAssertion(user.id())
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "You have no passkey yet."));
        var options = asserting.options();
        return new PasskeyAssertionOptions(
                asserting.challengeId(),
                options.getChallenge().toBase64UrlString(),
                options.getRpId(),
                options.getAllowCredentials().stream()
                        .map(CredentialDescriptor::of)
                        .toList(),
                options.getTimeout().toMillis());
    }

    /**
     * A passkey tap in place of signing in again: this sign-in counts as fresh for the next ten minutes, as if the person
     * had just signed in. 400 {@code passkey-not-accepted} when it doesn't check out.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PostMapping("/proofs")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void prove(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @Valid @RequestBody PasskeyAssertion request) {
        var signedIn = authentication instanceof IdentityAuthenticationToken token ? token.authTime() : null;
        if (signedIn == null || signedIn.isEmpty() || !passkeys.check(user.id(), request.assertion())) {
            throw ApiProblem.of(Problem.PASSKEY_NOT_ACCEPTED, "That passkey didn't check out. Try again.");
        }
        jdbc.sql("""
                        insert into identity.passkey_proofs (user_id, signed_in_at, proved_at)
                        values (:user, :signedIn, :now)
                        on conflict (user_id, signed_in_at) do update set proved_at = excluded.proved_at
                        """)
                .param("user", user.id())
                .param("signedIn", Timestamp.from(signedIn.get()))
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
        security.record(SecurityLog.Kind.PASSKEY_USED, user.id());
    }

    private void requireFresh(Authentication authentication) {
        if (!fresh.within(authentication, FRESH)) {
            throw ApiProblem.of(
                    Problem.FRESH_SIGN_IN_REQUIRED, "Sign in again, then add the passkey within 10 minutes.");
        }
    }
}
