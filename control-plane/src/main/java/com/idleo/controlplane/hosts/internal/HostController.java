package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.IdempotentRequests;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.HostListings;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.FreshSignIn;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.identity.RequiresAcceptedTerms;
import com.idleo.controlplane.identity.RequiresUnlocked;
import com.idleo.controlplane.identity.Side;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's hosts. See the hosts module's package documentation. */
@RestController
@RequestMapping("/v1/hosts")
class HostController {

    static final String IDEMPOTENCY_TABLE = "hosts.idempotency_keys";

    /** How fresh a sign-in that changes a price already set must be, as one that changes where payouts go. */
    static final Duration FRESH_FOR_A_PRICE = Duration.ofMinutes(10);

    private final FreshSignIn fresh;
    private final HostService hosts;
    private final HostListingService listings;
    private final HostViews views;
    private final IdempotentRequests idempotency;

    private final Flags flags;

    HostController(
            HostService hosts,
            HostListingService listings,
            HostViews views,
            IdempotentRequests idempotency,
            Flags flags,
            FreshSignIn fresh) {
        this.fresh = fresh;
        this.flags = flags;
        this.hosts = hosts;
        this.listings = listings;
        this.views = views;
        this.idempotency = idempotency;
    }

    /**
     * A host's listing (ADR 0015): its price is {@code pricePerHour}, in minor units of the owner's currency (ADR 0066), or
     * {@code batchPricePaisePerMin} for an owner paid in INR, and exactly one of them. A host runs one session at a time, so there's no number of them to set. {@code keepFreeGb} left out keeps what the host has (20 GB for a new host, ADR 0023).
     */
    record ListingRequest(
            @Nullable @Min(1) Integer batchPricePaisePerMin,
            @Nullable @Min(1) Long pricePerHour,
            @NotNull @Min(60) @Max(95) Integer gpuTempCapC,

            @Min(HostListings.Listing.MIN_KEEP_FREE_GB) @Max(HostListings.Listing.MAX_KEEP_FREE_GB) @Nullable
            Integer keepFreeGb) {}

    @RequiresAcceptedTerms
    @RequiresUnlocked(Side.HOSTING)
    @BrowserSignInOnly
    @PutMapping("/{id}/listing")
    HostListings.Listing putListing(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @PathVariable UUID id,
            @Valid @RequestBody ListingRequest request) {
        views.owned(user.id(), id);
        var price = listings.priceAsked(user.id(), request.pricePerHour(), request.batchPricePaisePerMin());
        // A stolen session can't reprice a laptop: a first price, or the limits alone, needs no more than a sign-in.
        var reprices = listings.listing(id)
                .filter(current -> current.pricePerHour() != price.perHour().minorUnits())
                .isPresent();
        if (reprices && !fresh.within(authentication, FRESH_FOR_A_PRICE)) {
            throw ApiProblem.of(
                    Problem.FRESH_SIGN_IN_REQUIRED,
                    "Sign in again: changing your price needs a sign-in in the last 10 minutes.");
        }
        return listings.put(user.id(), id, price, request.gpuTempCapC(), request.keepFreeGb())
                .orElseThrow(HostViews::notFound);
    }

    record CreateHostRequest(@NotBlank @Size(max = 100) String name) {}

    record HostList(List<HostViews.HostResponse> hosts) {}

    record EnrolmentCodeResponse(String code, Instant expiresAt) {}

    @RequiresAcceptedTerms
    @RequiresUnlocked(Side.HOSTING)
    @BrowserSignInOnly
    @PostMapping
    @ApiResponse(
            responseCode = "201",
            description = "The new host; a repeat with the same key returns the first response",
            headers = @Header(name = "Location", description = "The host's URL", schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = HostViews.HostResponse.class)))
    ResponseEntity<String> create(
            @AuthenticationPrincipal CurrentUser user,
            @RequestHeader(name = IdempotentRequests.HEADER, required = false) @Nullable String idempotencyKey,
            @Valid @RequestBody CreateHostRequest request) {
        return idempotency.execute(IDEMPOTENCY_TABLE, user.id(), idempotencyKey, request, () -> {
            flags.require(Flag.HOSTS_LINK);
            var host = hosts.create(user.id(), request.name().strip());
            return ResponseEntity.created(URI.create("/v1/hosts/" + host.id())).body(views.view(host));
        });
    }

    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping
    HostList list(@AuthenticationPrincipal CurrentUser user) {
        return new HostList(views.views(hosts.list(user.id())));
    }

    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping("/{id}")
    HostViews.HostResponse get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return views.view(views.owned(user.id(), id));
    }

    /** The code is shown once and never stored, so the response must not be cached either. */
    @RequiresAcceptedTerms
    @RequiresUnlocked(Side.HOSTING)
    @BrowserSignInOnly
    @PostMapping("/{id}/enrolment-code")
    @ApiResponse(
            responseCode = "201",
            description = "A one-time code, shown once and never stored",
            content = @Content(schema = @Schema(implementation = EnrolmentCodeResponse.class)))
    ResponseEntity<EnrolmentCodeResponse> issueEnrolmentCode(
            @AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        views.owned(user.id(), id);
        flags.require(Flag.HOSTS_LINK);
        var issued = hosts.issueCode(user.id(), id).orElseThrow(HostViews::notFound);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(new EnrolmentCodeResponse(issued.code(), issued.expiresAt()));
    }
}
