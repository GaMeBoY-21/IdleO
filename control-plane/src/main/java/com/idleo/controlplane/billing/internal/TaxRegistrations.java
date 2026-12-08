package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Countries;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where we're registered for tax outside India (ADR 0066), {@code legal.tax.registrations}: our number by the country's
 * code in lower case, or {@code eu} for the One Stop Shop, which covers every EU country without a number of its own.
 */
@ConfigurationProperties("legal.tax")
record TaxRegistrations(@Nullable Map<String, String> registrations) {

    Optional<String> of(String country) {
        if (registrations == null) {
            return Optional.empty();
        }
        var own = registrations.get(country.toLowerCase(Locale.ROOT));
        return Optional.ofNullable(own == null && Countries.EU.contains(country) ? registrations.get("eu") : own)
                .filter(number -> !number.isBlank());
    }
}
