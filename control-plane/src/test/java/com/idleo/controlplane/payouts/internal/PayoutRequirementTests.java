package com.idleo.controlplane.payouts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.Markets;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** A country opens for hosting with no payout keys only while payouts are paused, and they stay paused until there are. */
class PayoutRequirementTests {

    private final PayoutProvider razorpayX = mock(PayoutProvider.class);
    private final Markets markets = mock(Markets.class);
    private final Flags flags = mock(Flags.class);
    private final PayoutRequirement requirement;

    PayoutRequirementTests() {
        when(razorpayX.by()).thenReturn(Markets.PayoutBy.RAZORPAYX);
        when(razorpayX.title()).thenReturn("RazorpayX");
        when(razorpayX.pays(any())).thenReturn(true);
        requirement = new PayoutRequirement(
                new PayoutProviders(List.of(razorpayX)), markets, flags, way -> java.util.Optional.empty());
    }

    private static Markets.Market india(boolean hosting) {
        return new Markets.Market(
                "IN",
                false,
                hosting,
                Currency.getInstance("INR"),
                Markets.PaymentBy.RAZORPAY,
                Markets.PayoutBy.RAZORPAYX,
                Markets.TaxBy.INDIA,
                Locale.ENGLISH,
                "in",
                "91");
    }

    @Test
    void withoutKeysItOpensOnlyWhilePayoutsArePaused() {
        when(razorpayX.enabled()).thenReturn(false);

        when(flags.paused(Flag.PAYOUTS_SEND)).thenReturn(false);
        assertThat(requirement.missing(india(false), true))
                .contains("RazorpayX's keys aren't set: pause payouts to open it with payouts off.");

        when(flags.paused(Flag.PAYOUTS_SEND)).thenReturn(true);
        assertThat(requirement.missing(india(false), true)).isEmpty();
    }

    @Test
    void openWithoutKeysPayoutsAreOffAndCantRunAgain() {
        when(razorpayX.enabled()).thenReturn(false);
        when(markets.all()).thenReturn(List.of(india(true)));

        assertThat(requirement.limit(india(true), true)).contains("Payouts off");
        assertThat(requirement.missing(Flag.PAYOUTS_SEND))
                .contains("Payouts stay paused until RazorpayX's keys are set: a country is open with payouts off.");
        assertThat(requirement.missing(Flag.TOPUPS)).isEmpty();
    }

    @Test
    void withKeysPayoutsRunAgainAndNothingIsOff() {
        when(razorpayX.enabled()).thenReturn(true);
        when(markets.all()).thenReturn(List.of(india(true)));
        when(flags.paused(Flag.PAYOUTS_SEND)).thenReturn(false);

        assertThat(requirement.missing(india(true), true)).isEmpty();
        assertThat(requirement.limit(india(true), true)).isEmpty();
        assertThat(requirement.missing(Flag.PAYOUTS_SEND)).isEmpty();
    }

    @Test
    void rentingIsNotItsToSay() {
        when(razorpayX.enabled()).thenReturn(false);
        when(flags.paused(Flag.PAYOUTS_SEND)).thenReturn(false);

        assertThat(requirement.missing(india(false), false)).isEmpty();
        assertThat(requirement.limit(india(true), false)).isEmpty();
    }
}
