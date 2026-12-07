package com.idleo.controlplane.markets.internal;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The sanctions lists' official files (ADR 0066), each free, public and read without an account; one with no address isn't
 * read.
 *
 * @param timeout how long one file may take: OFAC's is 30 MB
 */
@ConfigurationProperties("markets.sanctions")
@Validated
record SanctionsProperties(
        @Nullable URI ofacUrl,
        @Nullable URI unUrl,
        @Nullable URI euUrl,
        @NotNull Duration timeout) {}
