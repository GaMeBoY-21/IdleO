package com.idleo.controlplane.identity.internal;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The request limits: requests a minute for each signed-in person, or for each
 * address when there's no sign-in; reads of a session's logs a minute, which a live log view makes often and so have
 * their own count; CLI sign-ins started an hour from one address; host links asked for an hour from one address; and
 * batches of real visits' vitals a minute from one address (ADR 0036), counted apart from everything else; and
 * messages to support an hour, from each person or address (ADR 0037), signed in or not; and SMS sign-in codes per number,
 * device and address an hour and in all a day ({@link PhoneCodes}, ADR 0068); and checks of whether a username is free,
 * a minute and an hour for each person (ADR 0077); and messages' own, a minute for each person: reads, acknowledgements,
 * typing, reactions, edits and searches (ADR 0082); and sign-in codes by email per email, device and address an hour and in
 * all a day ({@link EmailCodes}, ADR 0084).
 */
@ConfigurationProperties("limits")
@Validated
record RequestLimitsProperties(
        @DefaultValue("60") @Positive int requestsPerMinute,
        @DefaultValue("10") @Positive int cliLoginsPerHour,
        @DefaultValue("10") @Positive int hostLinksPerHour,
        @DefaultValue("120") @Positive int logReadsPerMinute,
        @DefaultValue("30") @Positive int vitalsPerMinute,
        @DefaultValue("5") @Positive int supportMessagesPerHour,
        @DefaultValue("120") @Positive int adminSearchesPerMinute,
        @DefaultValue("3") @Positive int phoneCodesPerNumberPerHour,
        @DefaultValue("5") @Positive int phoneCodesPerDevicePerHour,
        @DefaultValue("10") @Positive int phoneCodesPerAddressPerHour,
        @DefaultValue("200") @Positive int phoneCodesPerDay,
        @DefaultValue("20") @Positive int usernameChecksPerMinute,
        @DefaultValue("120") @Positive int usernameChecksPerHour,
        @DefaultValue("240") @Positive int messageReadsPerMinute,
        @DefaultValue("90") @Positive int messageAcksPerMinute,
        @DefaultValue("60") @Positive int typingPerMinute,
        @DefaultValue("30") @Positive int messageReactionsPerMinute,
        @DefaultValue("10") @Positive int messageEditsPerMinute,
        @DefaultValue("20") @Positive int messageSearchesPerMinute,
        @DefaultValue("5") @Positive int emailCodesPerEmailPerHour,
        @DefaultValue("10") @Positive int emailCodesPerDevicePerHour,
        @DefaultValue("10") @Positive int emailCodesPerAddressPerHour,
        @DefaultValue("60") @Positive int emailCodesPerDay) {}
