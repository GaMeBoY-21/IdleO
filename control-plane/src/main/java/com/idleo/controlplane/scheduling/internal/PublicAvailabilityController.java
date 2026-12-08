package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Paise;
import java.time.Duration;
import java.util.Currency;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The pricing page's numbers (ADR 0029): {@code GET /v1/public/availability}, with no sign-in. It is limited per
 * address like every other call without one, cached for a minute in the server and in {@code Cache-Control}, and
 * never has a host's identity or a count of hosts in it.
 */
@RestController
@RequestMapping("/v1/public/availability")
class PublicAvailabilityController {

    private final PublicAvailability availability;
    private final Markets markets;

    PublicAvailabilityController(PublicAvailability availability, Markets markets) {
        this.availability = availability;
        this.markets = markets;
    }

    /** Prices in {@code currency}, or in the one people in {@code country} pay in; in rupees without either (ADR 0066). */
    @GetMapping
    ResponseEntity<PublicAvailability.PublicAvailabilityAnswer> get(
            @RequestParam(required = false) @Nullable String currency,
            @RequestParam(required = false) @Nullable String country) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic())
                .body(availability.get(asked(currency, country)));
    }

    /** The visitor's currency; INR for none, or for anything that isn't one. */
    private Currency asked(@Nullable String code, @Nullable String country) {
        try {
            if (code == null) {
                return country == null ? Paise.INR : markets.of(country.strip()).currency();
            }
            var currency = Currency.getInstance(code.strip());
            return currency.getDefaultFractionDigits() < 0 ? Paise.INR : currency;
        } catch (IllegalArgumentException notOne) {
            return Paise.INR;
        }
    }
}
