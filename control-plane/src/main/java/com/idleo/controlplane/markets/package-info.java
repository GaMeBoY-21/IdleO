/**
 * The markets module (ADR 0066). Owns: how IdleO works in each country ({@code markets.markets}, every ISO 3166-1 country),
 * the people waiting for one to open ({@code markets.waitlist}), and the sanctions lists and what screening found. Its tables
 * live in the {@code markets} database schema, and no other module reads them: they ask through the shared kernel's {@link
 * com.idleo.controlplane.Markets} and {@link com.idleo.controlplane.SanctionsScreening}, which this module implements.
 *
 * <ul>
 *   <li>{@code GET /v1/public/markets}, with no sign-in: every country and what's open there. {@code POST
 *       /v1/public/country-waitlist}: an email address to tell when one opens; {@code POST
 *       /v1/public/country-waitlist/leave} takes it back.
 *   <li>{@code GET /admin/v1/markets}; {@code POST /admin/v1/markets/{country}/open} and {@code /settings}, which another
 *       admin approves, and {@code /close}, at once, as stopping always is. Closing stops new sign-ups, bookings and hosts
 *       there; a running session finishes, and what's owed is paid.
 *   <li>{@code GET /admin/v1/sanctions-matches}, and {@code /{id}/clear} and {@code /{id}/confirm}.
 * </ul>
 *
 * <p>India is open and every other country is off. One opens only once its providers, its tax rules, its exchange rate and its
 * final legal texts exist ({@code Readiness}); a country under comprehensive sanctions never does, which the database
 * enforces too.
 */
@ApplicationModule(allowedDependencies = {"identity", "notifications"})
package com.idleo.controlplane.markets;

import org.springframework.modulith.ApplicationModule;
