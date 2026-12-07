package com.idleo.controlplane.billing.internal;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Reference exchange rates (ADR 0066).
 *
 * @param url the European Central Bank's daily file; with none, no rates are fetched and only bookings within one currency
 *     are taken
 * @param marginBasisPoints our margin on a conversion, its own revenue line: 200 is 2%
 * @param staleAfter rates older than this convert nothing: the bank publishes every working day, so a longer gap is a fault
 */
@ConfigurationProperties("billing.exchange-rates")
@Validated
record ExchangeRateProperties(
        @Nullable URI url,
        @Min(0) @Max(2000) int marginBasisPoints,
        @NotNull Duration timeout,
        @NotNull Duration staleAfter) {}
