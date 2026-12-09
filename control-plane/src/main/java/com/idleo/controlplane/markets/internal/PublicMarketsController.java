package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Matches;
import com.idleo.controlplane.identity.OpenToHeldAccounts;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import com.idleo.controlplane.identity.Side;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which countries are open (ADR 0066), for the website and the sign-up, and the list of people to tell when another is. No
 * sign-in, limited per address like every signed-out call; and open to someone who has signed in and has no invite code yet,
 * who is asked for their country before they can agree to anything.
 */
@RestController
class PublicMarketsController {

    private final Markets markets;
    private final Waitlist waitlist;

    PublicMarketsController(Markets markets, Waitlist waitlist) {
        this.markets = markets;
        this.waitlist = waitlist;
    }

    /**
     * One country.
     *
     * @param country ISO 3166-1 alpha-2; the app writes its name
     * @param currency what an account there pays and is paid in
     * @param language its default language, as a BCP 47 tag
     * @param callingCode what its phone numbers start with, without the {@code +}; none where phone sign-in isn't offered
     */
    record PublicMarket(
            String country,
            boolean renting,
            boolean hosting,
            String currency,
            String language,
            @org.jspecify.annotations.Nullable String callingCode) {}

    record PublicMarkets(List<PublicMarket> countries) {}

    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @GetMapping("/v1/public/markets")
    ResponseEntity<PublicMarkets> list() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic())
                .body(new PublicMarkets(markets.all().stream()
                        .map(market -> new PublicMarket(
                                market.country(),
                                market.renting(),
                                market.hosting(),
                                market.currency().getCurrencyCode(),
                                market.language().toLanguageTag(),
                                market.callingCode()))
                        .toList()));
    }

    record JoinWaitlistRequest(
            @NotBlank @Matches("[A-Z]{2}") String country,

            @NotBlank @Matches("renting|hosting") @Schema(allowableValues = {"renting", "hosting"})
            String side,

            @NotBlank @Matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") @Size(max = 254)
            String email) {}

    /** @param leaveToken takes the address back, at {@code /v1/public/country-waitlist/leave} */
    record JoinedWaitlist(String leaveToken) {}

    /** Keeps an email address to tell when the country opens, and for nothing else. */
    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @PostMapping("/v1/public/country-waitlist")
    @ResponseStatus(HttpStatus.CREATED)
    JoinedWaitlist join(@Valid @RequestBody JoinWaitlistRequest request) {
        try {
            markets.of(request.country());
        } catch (IllegalArgumentException unknown) {
            throw ApiProblem.invalid("country", "isn't a country's two-letter code.");
        }
        return new JoinedWaitlist(waitlist.join(
                request.country(), Side.valueOf(request.side().toUpperCase(Locale.ROOT)), request.email()));
    }

    record LeaveWaitlistRequest(@NotBlank @Size(max = 64) String leaveToken) {}

    /** Deletes the address; the same answer whether we had it or not. */
    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @PostMapping("/v1/public/country-waitlist/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void leave(@Valid @RequestBody LeaveWaitlistRequest request) {
        waitlist.leave(request.leaveToken());
    }
}
