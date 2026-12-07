package com.idleo.controlplane.sessions;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;

/**
 * What a renter's booking is priced and placed by (ADR 0066): the quote it locks, which says what a host's price is in their
 * currency, and where its host may be.
 */
public record RenterTerms(ExchangeRates.Quote quote, HostsIn hostsIn, String country) {

    /** Someone looking around: today's rates, hosts anywhere. */
    public static RenterTerms browsing(AccountProfile renter, ExchangeRates rates) {
        return new RenterTerms(rates.current(renter.currency()), HostsIn.ANYWHERE, renter.country());
    }

    /** Whether a host at {@code price} in {@code hostCountry} can be offered to this renter at all. */
    public boolean allow(HourlyPrice price, String hostCountry) {
        return quote.covers(price.currency()) && hostsIn.allows(hostCountry, country);
    }

    /** The host's price as this renter pays it. */
    public HourlyPrice priceOf(HourlyPrice host) {
        return quote.forRenter(host);
    }
}
