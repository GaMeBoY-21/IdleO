package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Matches;
import com.idleo.controlplane.OpenDuringMaintenance;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.FreshSignIn;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The ways into an account (ADR 0068). The provider proves and links each one; here the app asks leave first:
 *
 * <ul>
 *   <li>{@code POST /v1/public/phone-codes}: before the provider is asked to send an SMS code, signed in (adding a
 *       number) or not (signing in): the open countries and our limits ({@link PhoneCodes}). The same answer whether or
 *       not the number has an account.
 *   <li>{@code POST /v1/public/email-codes}: sends a sign-in code to an email, and {@code POST
 *       /v1/public/email-codes/{id}/confirm}: the right one gives what the browser finishes signing in with, or adding the
 *       email, at the provider ({@link EmailCodes}, ADR 0084).
 *   <li>{@code PUT} and {@code DELETE /v1/me/password}: the browser has set a password at the provider, or wants it off
 *       ({@link Passwords}). The password itself never comes here.
 *   <li>{@code POST /v1/me/ways-in/{way}/permits}: before removing a way in or changing the email or number: a fresh
 *       sign-in (or a passkey tap), never the last way in, and never while support must check the account. The next token
 *       that shows the change signs out every other device ({@link WayInFollower}).
 * </ul>
 */
@RestController
class WaysInController {

    private final PhoneCodes phoneCodes;
    private final EmailCodes emailCodes;
    private final Passwords passwords;
    private final WayInPermits permits;
    private final FreshSignIn fresh;
    private final NumberChecks numberChecks;
    private final JdbcClient jdbc;

    WaysInController(
            PhoneCodes phoneCodes,
            EmailCodes emailCodes,
            Passwords passwords,
            WayInPermits permits,
            FreshSignIn fresh,
            NumberChecks numberChecks,
            JdbcClient jdbc) {
        this.phoneCodes = phoneCodes;
        this.emailCodes = emailCodes;
        this.passwords = passwords;
        this.permits = permits;
        this.fresh = fresh;
        this.numberChecks = numberChecks;
        this.jdbc = jdbc;
    }

    /**
     * @param phoneNumber the number, in E.164 with its country code ({@code +919876543210})
     * @param device an id the app made for this browser and keeps, so one device is limited however many numbers it asks
     */
    record PhoneCodeRequest(
            @NotBlank @Size(max = 16) String phoneNumber,
            @NotBlank @Matches("[A-Za-z0-9-]{8,64}") String device) {}

    /**
     * Whether the app may ask the provider for an SMS code to this number: 204 when it may. 403 {@code country-not-open}
     * for a number in a country that isn't open, 429 {@code rate-limited} past a limit per number, device or address, and
     * 503 {@code phone-codes-paused} once the day's codes are spent, each with {@code Retry-After}. Open during maintenance,
     * like signing in.
     */
    @OpenToWaitingUsers
    @OpenDuringMaintenance
    @BrowserSignInOnly
    @PostMapping("/v1/public/phone-codes")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void phoneCode(@Valid @RequestBody PhoneCodeRequest request, HttpServletRequest http) {
        phoneCodes.ask(request.phoneNumber(), request.device(), http.getRemoteAddr());
    }

    /**
     * @param email where to send the code
     * @param device an id the app made for this browser and keeps, so one device is limited however many emails it asks
     */
    record EmailCodeRequest(
            @NotBlank @Matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") @Size(max = 254)
            String email,

            @NotBlank @Matches("[A-Za-z0-9-]{8,64}") String device) {}

    /**
     * @param id names this try, for confirming
     * @param expiresAt when the code stops working
     * @param againAt when another may be asked for
     */
    record EmailCodeSent(UUID id, Instant expiresAt, Instant againAt) {}

    /**
     * Sends a 6-digit code to the email, and ends the last one sent there. The same answer whether or not the email has an
     * account. 429 {@code rate-limited} within 30 seconds of the last or past a limit per email, device or address; 503
     * {@code email-codes-paused} once the day's codes are spent; 503 {@code email-code-not-sent} when it couldn't be sent;
     * each with {@code Retry-After}. Open during maintenance, like signing in.
     */
    @OpenToWaitingUsers
    @OpenDuringMaintenance
    @BrowserSignInOnly
    @PostMapping("/v1/public/email-codes")
    @ResponseStatus(HttpStatus.CREATED)
    EmailCodeSent emailCode(@Valid @RequestBody EmailCodeRequest request, HttpServletRequest http) {
        var asked = emailCodes.ask(request.email(), request.device(), http.getRemoteAddr());
        return new EmailCodeSent(asked.id(), asked.expiresAt(), asked.again());
    }

    record EmailCodeConfirm(@NotBlank @Matches("[0-9]{6}") String code) {}

    /** @param linkCode the provider's own code, to finish signing in with, or adding the email, once */
    record EmailCodeConfirmed(String linkCode) {}

    /**
     * What the right code gives, once. 400 {@code email-code-wrong} with the tries left; 410 {@code email-code-ended} for one
     * used, replaced, expired, out of tries or never sent.
     */
    @OpenToWaitingUsers
    @OpenDuringMaintenance
    @BrowserSignInOnly
    @PostMapping("/v1/public/email-codes/{id}/confirm")
    EmailCodeConfirmed confirmEmailCode(@PathVariable UUID id, @Valid @RequestBody EmailCodeConfirm request) {
        return new EmailCodeConfirmed(emailCodes.confirm(id, request.code()));
    }

    /**
     * The browser has just set the account's password at the provider: kept as when, ending every other sign-in and telling
     * the person, unless it's part of signing up. 403 {@code fresh-sign-in-required} without a sign-in or passkey tap in the
     * last 10 minutes; 403 {@code email-required} without a verified email; 403 {@code account-check-required} while support
     * must check the account.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PutMapping("/v1/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void passwordChosen(@AuthenticationPrincipal CurrentUser user, Authentication authentication) {
        passwords.chosen(user.id(), authentication);
    }

    /** Takes the password off the account: a code to the email still signs in. Refused as setting one is. */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @DeleteMapping("/v1/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removePassword(@AuthenticationPrincipal CurrentUser user, Authentication authentication) {
        passwords.remove(user.id(), authentication);
    }

    record PermitRequest(
            @NotBlank @Matches("remove|change") @Schema(allowableValues = {"remove", "change"})
            String action) {}

    /**
     * Leave, for five minutes, to remove a way in ({@code google} or {@code phone}) or change one ({@code email} or {@code
     * phone}) at the provider. 403 {@code fresh-sign-in-required} without a sign-in or passkey tap in the last 10 minutes;
     * 403 {@code account-check-required} while support must check the account; 409 {@code last-way-in} for the only one;
     * 409 {@code email-kept} to remove the email; 404 for a way the account doesn't have.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PostMapping("/v1/me/ways-in/{way}/permits")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void permit(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @PathVariable String way,
            @Valid @RequestBody PermitRequest request) {
        var ways = ways(user.id());
        var which = java.util.Arrays.stream(WaysIn.Way.values())
                .filter(known -> known.code().equals(way))
                .findFirst()
                .orElse(null);
        if (which == null || !ways.contains(which)) {
            throw ApiProblem.of(Problem.NOT_FOUND, "The account can't sign in that way.");
        }
        var remove = request.action().equals("remove");
        if (remove && which == WaysIn.Way.EMAIL) {
            throw ApiProblem.of(Problem.EMAIL_KEPT, "Change the email to another address instead.");
        }
        if (!remove && which == WaysIn.Way.GOOGLE) {
            throw ApiProblem.invalid("action", "Google can be removed or added, not changed.");
        }
        if (remove && ways.size() == 1) {
            throw ApiProblem.of(Problem.LAST_WAY_IN, "Add another way to sign in before removing this one.");
        }
        if (numberChecks.heldForSupport(user.id())) {
            throw ApiProblem.of(
                    Problem.ACCOUNT_CHECK_REQUIRED, "Support has to check the account before its ways in change.");
        }
        if (!fresh.within(authentication, UserPasskeyController.FRESH)) {
            throw ApiProblem.of(
                    Problem.FRESH_SIGN_IN_REQUIRED,
                    "Sign in again or use your passkey, then try this within 10 minutes.");
        }
        permits.grant(user.id(), which);
    }

    private java.util.Set<WaysIn.Way> ways(UUID userId) {
        return jdbc.sql("select ways_in from identity.users where id = :id")
                .param("id", userId)
                .query((rs, n) ->
                        WaysIn.fromCodes((String[]) rs.getArray("ways_in").getArray()))
                .single();
    }
}
