package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Money in any currency (ADR 0066): its own digits, and never two currencies in one sum. */
class MoneyTests {

    @Test
    void twoCurrenciesNeverMeetInASumOrAComparison() {
        var dollars = Money.of(100, "USD");
        var rupees = Paise.of(100);
        assertThatThrownBy(() -> dollars.plus(rupees)).isInstanceOf(Money.MixedCurrencies.class);
        assertThatThrownBy(() -> dollars.minus(rupees)).isInstanceOf(Money.MixedCurrencies.class);
        assertThatThrownBy(() -> dollars.isGreaterThan(rupees)).isInstanceOf(Money.MixedCurrencies.class);
        assertThat(dollars).isNotEqualTo(rupees);
    }

    @Test
    void aCurrencyWithoutAMinorUnitIsntMoney() {
        assertThatThrownBy(() -> Money.of(1, "XAU")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(1, "nope")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anHourlyPriceChargesMinutesToTheMinorUnit() {
        var price = HourlyPrice.of(24, "USD");
        assertThat(price.forMinutes(1)).isEqualTo(Money.of(1, "USD"));
        assertThat(price.forMinutes(15)).isEqualTo(Money.of(6, "USD"));
        assertThat(price.forMinutes(60)).isEqualTo(Money.of(24, "USD"));
        assertThat(HourlyPrice.ofPaisePerMinute(33).forMinutes(7)).isEqualTo(Paise.of(231));
    }

    @Test
    void aQuoteRoundsTheRentersPriceUpAndConvertsWithoutTheMargin() {
        var quote = TestRates.quote("USD");
        assertThat(quote.forRenter(HourlyPrice.ofPaisePerMinute(33))).isEqualTo(HourlyPrice.of(24, "USD"));
        assertThat(quote.convert(Paise.of(1_584), Money.of(0, "USD").currency()))
                .isEqualTo(Money.of(18, "USD"));
        assertThat(quote.covers(Money.of(0, "CHF").currency())).isFalse();
    }

    @Test
    void offeredAmountsAreRoundFigures() {
        assertThat(RoundAmounts.round(579)).isEqualTo(500);
        assertThat(RoundAmounts.round(116)).isEqualTo(100);
        assertThat(RoundAmounts.round(1)).isEqualTo(1);
        assertThat(RoundAmounts.round(17_500)).isEqualTo(20_000);
    }
}
