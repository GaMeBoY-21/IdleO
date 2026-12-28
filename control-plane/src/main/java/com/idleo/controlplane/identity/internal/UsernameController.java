package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdempotentRequests;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.FreshSignIn;
import com.idleo.controlplane.identity.OpenToAnyKey;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Usernames (ADR 0077): whether one can be had, and choosing or changing one's own. Open to an account without a name
 * and to a waiting one, since choosing is part of setting an account up. There's no way to look anyone up by name.
 */
@RestController
class UsernameController {

    static final String IDEMPOTENCY_TABLE = "identity.idempotency_keys";

    private final UsernameStore usernames;
    private final FreshSignIn fresh;
    private final IdempotentRequests idempotency;

    UsernameController(UsernameStore usernames, FreshSignIn fresh, IdempotentRequests idempotency) {
        this.usernames = usernames;
        this.fresh = fresh;
        this.idempotency = idempotency;
    }

    /**
     * Whether a name can be had.
     *
     * @param name the name as it would be stored: lowercase, without spaces around it
     * @param status {@code available}; {@code yours} when it's the asker's name now; {@code taken} when someone has it
     *     or had it; {@code reserved}; or {@code invalid}, with {@code detail} saying what to change
     * @param suggestions free names like it, when it's taken or reserved
     */
    record UsernameAvailability(
            String name,

            @Schema(allowableValues = {"available", "yours", "taken", "reserved", "invalid"})
            String status,

            @Nullable String detail,
            List<String> suggestions) {

        static UsernameAvailability of(UsernameStore.Check answer) {
            return switch (answer) {
                case UsernameStore.Check.Available a ->
                    new UsernameAvailability(a.name(), "available", null, List.of());
                case UsernameStore.Check.Yours y -> new UsernameAvailability(y.name(), "yours", null, List.of());
                case UsernameStore.Check.Taken t -> new UsernameAvailability(t.name(), "taken", null, t.suggestions());
                case UsernameStore.Check.Reserved r ->
                    new UsernameAvailability(r.name(), "reserved", null, r.suggestions());
                case UsernameStore.Check.Invalid i ->
                    new UsernameAvailability(i.name(), "invalid", i.detail(), List.of());
            };
        }
    }

    /** The name to have, in any case; it's stored lowercase. */
    record ChooseUsernameRequest(@NotNull @Size(max = 64) String username) {}

    /**
     * The account's username.
     *
     * @param changeableFrom when it can next change; null when it can now
     */
    record UsernameResponse(String username, @Nullable Instant changeableFrom) {}

    /**
     * Whether {@code name} can be had: answered only as available or not, never with who has it. Limited per person
     * ({@code limits.username-checks-per-minute} and {@code -per-hour}), so names can't be listed by guessing.
     */
    @OpenToWaitingUsers
    @OpenToAnyKey
    @GetMapping("/v1/usernames/{name}/availability")
    UsernameAvailability availability(@AuthenticationPrincipal CurrentUser user, @PathVariable String name) {
        return UsernameAvailability.of(usernames.availability(user.id(), name));
    }

    /**
     * Chooses the account's username, or changes it: at most once every 30 days, after a sign-in in the last 10 minutes
     * or a passkey tap. The old name is retired for good. 409 {@code username-taken} and 422 {@code username-reserved}
     * carry {@code suggestions}; 422 {@code username-invalid} says what to change; 409 {@code username-change-too-soon}
     * carries {@code changeableFrom}. Choosing the name the account has changes nothing. Only a browser's sign-in: the
     * name is who the person is to everyone they rent with, so a key can't change it.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PutMapping("/v1/me/username")
    @ApiResponse(
            responseCode = "200",
            description = "The account's username now",
            content = @Content(schema = @Schema(implementation = UsernameResponse.class)))
    ResponseEntity<String> choose(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @RequestHeader(name = IdempotentRequests.HEADER, required = false) @Nullable String idempotencyKey,
            @Valid @RequestBody ChooseUsernameRequest request) {
        return idempotency.execute(IDEMPOTENCY_TABLE, user.id(), idempotencyKey, request, () -> {
            var changing = usernames
                    .of(user.id())
                    .filter(held -> !held.equals(UsernameRules.normalise(request.username())))
                    .isPresent();
            // A name that can't be had is said first: there's no point signing in again for it.
            if (changing
                    && UsernameRules.judge(request.username()).allowed()
                    && !fresh.within(authentication, UserPasskeyController.FRESH)) {
                throw ApiProblem.of(
                        Problem.FRESH_SIGN_IN_REQUIRED,
                        "Sign in again or use your passkey, then change your username within 10 minutes.");
            }
            var name = switch (usernames.choose(user.id(), request.username())) {
                case UsernameStore.Choice.Chosen chosen -> chosen.name();
                case UsernameStore.Choice.Unchanged unchanged -> unchanged.name();
                case UsernameStore.Choice.Taken taken ->
                    throw ApiProblem.of(
                            Problem.USERNAME_TAKEN,
                            "@" + taken.name() + " is taken. Try another.",
                            "suggestions",
                            taken.suggestions());
                case UsernameStore.Choice.Reserved reserved ->
                    throw ApiProblem.of(
                            Problem.USERNAME_RESERVED,
                            "That name is kept for IdleO. Try another.",
                            "suggestions",
                            reserved.suggestions());
                case UsernameStore.Choice.Invalid invalid ->
                    throw ApiProblem.of(Problem.USERNAME_INVALID, invalid.detail());
                case UsernameStore.Choice.TooSoon tooSoon ->
                    throw ApiProblem.of(
                            Problem.USERNAME_CHANGE_TOO_SOON,
                            "You changed your username in the last 30 days.",
                            "changeableFrom",
                            tooSoon.from().toString());
            };
            return ResponseEntity.ok(
                    new UsernameResponse(name, usernames.nextChange(user.id()).orElse(null)));
        });
    }
}
