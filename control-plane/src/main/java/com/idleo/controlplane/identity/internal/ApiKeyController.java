package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdempotentRequests;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.KeySpending;
import com.idleo.controlplane.identity.OpenToAnyKey;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's API keys (ADR 0025). Creating one needs a browser's sign-in ({@link KeyRules}); any key may
 * list them and revoke itself, and a full key any of them. Another person's key is a 404.
 */
@RestController
@RequestMapping("/v1/api-keys")
class ApiKeyController {

    /** Far above any month's rent, so a limit always fits where money is counted. */
    private static final long MAX_LIMIT = 100_000_000_000L;

    static final String IDEMPOTENCY_TABLE = "identity.idempotency_keys";

    private final ApiKeyStore keys;
    private final IdempotentRequests idempotency;
    private final FreshSignInCheck fresh;
    private final AccountProfiles profiles;
    private final ObjectProvider<KeySpending> spending;
    private final Clock clock;

    ApiKeyController(
            ApiKeyStore keys,
            IdempotentRequests idempotency,
            FreshSignInCheck fresh,
            AccountProfiles profiles,
            ObjectProvider<KeySpending> spending,
            Clock clock) {
        this.profiles = profiles;
        this.spending = spending;
        this.clock = clock;
        this.keys = keys;
        this.idempotency = idempotency;
        this.fresh = fresh;
    }

    /** A key as a list shows it: its name, its first characters and its scope, never its secret. */
    record ApiKeyResponse(
            UUID id,
            String name,

            @Schema(description = "The key's first characters, like idleo_k3j9x2mq, to recognise it by")
            String prefix,

            @Schema(
                    allowableValues = {"read", "full"},
                    description =
                            "For command lines from before scopes: read for a key that can only read, full for any "
                                    + "other. What the key may do is in access and scopes")
            String scope,

            @Schema(
                    allowableValues = {"read", "full", "custom"},
                    description = "read: everything a key may do, reading only. full: everything a key may do. custom: "
                            + "its scopes and nothing else")
            String access,

            List<String> scopes,
            @Schema(allowableValues = {"web", "cli-login"}) String createdVia,
            Instant createdAt,
            @Nullable Instant lastUsedAt,

            @Schema(description = "The country its last use came from, as ISO 3166-1 alpha-2; null when it isn't known")
            @Nullable
            String lastUsedCountry,

            @Schema(description = "When it stops working; null for never") @Nullable
            Instant expiresAt,

            @Schema(
                    description =
                            "The most its sessions may cost in a calendar month, in minor units; null for no limit")
            @Nullable
            Long monthlyLimit,

            @Schema(
                    description =
                            "What they cost so far this month, in minor units; a session that hasn't settled counts as "
                                    + "the most it may cost")
            long monthlySpent,

            String currency) {

        static ApiKeyResponse of(ApiKeyStore.Key key, Money spent) {
            return new ApiKeyResponse(
                    key.id(),
                    key.name(),
                    key.displayPrefix(),
                    coarse(key.access()),
                    key.access().kind().dbValue(),
                    key.access().codes(),
                    key.createdVia(),
                    key.createdAt(),
                    key.lastUsedAt(),
                    key.lastUsedCountry(),
                    key.expiresAt(),
                    key.perMonth() == null ? null : key.perMonth().minorUnits(),
                    spent.minorUnits(),
                    spent.currencyCode());
        }
    }

    record ApiKeyList(List<ApiKeyResponse> keys) {}

    /** A new key and, this once only, its secret. */
    record CreatedApiKey(
            UUID id,
            String name,
            String prefix,
            @Schema(allowableValues = {"read", "full"}) String scope,

            @Schema(allowableValues = {"read", "full", "custom"})
            String access,

            List<String> scopes,
            Instant createdAt,
            @Nullable Instant expiresAt,

            @Schema(description = "The key itself. It is shown only in this answer, never again")
            String key) {

        static CreatedApiKey of(ApiKeyStore.Created created) {
            var key = created.key();
            return new CreatedApiKey(
                    key.id(),
                    key.name(),
                    key.displayPrefix(),
                    coarse(key.access()),
                    key.access().kind().dbValue(),
                    key.access().codes(),
                    key.createdAt(),
                    key.expiresAt(),
                    created.secret());
        }
    }

    record CreateApiKeyRequest(
            @NotBlank @Size(max = 60) String name,

            @Schema(
                    allowableValues = {"read", "full"},
                    description =
                            "One of the two named sets: read, everything a key may do, reading only; full, everything "
                                    + "a key may do. Give this or scopes, not both")
            @Nullable
            String scope,

            @Schema(description = "Or the scopes it gets and nothing else, such as gpu:read and session:read")
            @Nullable
            @Size(max = 20)
            List<String> scopes,

            @Schema(description = "When it stops working; left out for never") @Nullable
            Instant expiresAt,

            @Schema(
                    description = "The most its sessions may cost in a calendar month, in minor units of the account's "
                            + "currency; left out for no limit")
            @Nullable
            @Positive
            @Max(MAX_LIMIT)
            Long monthlyLimit) {

        CreateApiKeyRequest {
            name = name == null ? null : name.strip();
        }
    }

    @OpenToAnyKey
    @GetMapping
    ApiKeyList list(@AuthenticationPrincipal CurrentUser user) {
        var none = profiles.of(user.id()).none();
        var counted = spending.getIfAvailable();
        var spent = counted == null ? Map.<UUID, Money>of() : counted.thisMonth(user.id());
        return new ApiKeyList(keys.list(user.id()).stream()
                .map(key -> ApiKeyResponse.of(key, spent.getOrDefault(key.id(), none)))
                .toList());
    }

    /** What a command line from before scopes calls this key. */
    private static String coarse(KeyAccess access) {
        var reads = access.readOnly()
                || access.scopes().stream().allMatch(scope -> scope.code().endsWith(":read"));
        return reads ? "read" : "full";
    }

    private static KeyAccess access(CreateApiKeyRequest request) {
        if ((request.scope() == null) == (request.scopes() == null)) {
            throw ApiProblem.invalid("scope", "give either scope or scopes");
        }
        if (request.scopes() != null) {
            return KeyAccess.of(scopes(request.scopes()));
        }
        return switch (request.scope()) {
            case "read" -> KeyAccess.READ;
            case "full" -> KeyAccess.FULL;
            default -> throw ApiProblem.invalid("scope", "must be read or full");
        };
    }

    /** The scopes a request names: at least one, each of them ours. */
    static Set<KeyScope> scopes(List<String> named) {
        var scopes = EnumSet.noneOf(KeyScope.class);
        for (var code : named) {
            scopes.add(KeyScope.of(code)
                    .orElseThrow(() -> ApiProblem.invalid(
                            "scopes",
                            "each must be one of "
                                    + Arrays.stream(KeyScope.values())
                                            .map(KeyScope::code)
                                            .collect(Collectors.joining(", ")))));
        }
        if (scopes.isEmpty()) {
            throw ApiProblem.invalid("scopes", "give at least one");
        }
        return scopes;
    }

    private ApiKeyStore.Bounds bounds(UUID userId, CreateApiKeyRequest request) {
        var ends = request.expiresAt();
        if (ends != null && !ends.isAfter(Instant.now(clock))) {
            throw ApiProblem.invalid("expiresAt", "must be in the future");
        }
        return new ApiKeyStore.Bounds(
                ends,
                request.monthlyLimit() == null ? null : profiles.of(userId).money(request.monthlyLimit()));
    }

    @BrowserSignInOnly
    @PostMapping
    @ApiResponse(
            responseCode = "201",
            description = "The new key, with its secret this once; a repeat with the same Idempotency-Key is a 409 "
                    + "secret-shown-once naming it",
            headers = @Header(name = "Location", description = "The key's URL", schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = CreatedApiKey.class)))
    ResponseEntity<String> create(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @RequestHeader(name = IdempotentRequests.HEADER, required = false) @Nullable String idempotencyKey,
            @Valid @RequestBody CreateApiKeyRequest request) {
        // Before the request is kept, so the same key tried again after a fresh sign-in makes the key.
        fresh.requireForAKey(authentication);
        var access = access(request);
        var bounds = bounds(user.id(), request);
        return idempotency.executeShownOnce(IDEMPOTENCY_TABLE, user.id(), idempotencyKey, request, () -> {
            var created = keys.create(user.id(), request.name(), access, bounds, ApiKeyStore.Via.WEB)
                    .orElseThrow(ApiKeyController::tooMany);
            return ResponseEntity.created(
                            URI.create("/v1/api-keys/" + created.key().id()))
                    .body(CreatedApiKey.of(created));
        });
    }

    @KeysOwnId("id")
    @OpenToAnyKey
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        if (!keys.revoke(user.id(), id)) {
            throw ApiProblem.of(Problem.NOT_FOUND, "There's no such API key.");
        }
    }

    static ApiProblem tooMany() {
        return ApiProblem.of(
                Problem.TOO_MANY_API_KEYS,
                "You have " + ApiKeyStore.MAX_ACTIVE + " keys. Revoke one you no longer use, then create this one.");
    }
}
