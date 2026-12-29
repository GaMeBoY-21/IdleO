package com.idleo.controlplane.billing.internal;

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
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A country opens for renting with no payment keys only while top-ups are paused, and they stay paused until there are. */
class PaymentRequirementTests {

    private final PaymentProvider razorpay = mock(PaymentProvider.class);
    private final Markets markets = mock(Markets.class);
    private final Flags flags = mock(Flags.class);
    private final PaymentRequirement requirement;

    PaymentRequirementTests() {
        when(razorpay.by()).thenReturn(Markets.PaymentBy.RAZORPAY);
        when(razorpay.title()).thenReturn("Razorpay");
        when(razorpay.takes(any())).thenReturn(true);
        requirement = new PaymentRequirement(
                new PaymentProviders(List.of(razorpay)), markets, flags, way -> java.util.Optional.empty());
    }

    private static Markets.Market india(boolean renting) {
        return new Markets.Market(
                "IN",
                renting,
                false,
                Currency.getInstance("INR"),
                Markets.PaymentBy.RAZORPAY,
                Markets.PayoutBy.RAZORPAYX,
                Markets.TaxBy.INDIA,
                Locale.ENGLISH,
                "in",
                "91");
    }

    private void topUpsPaused(boolean paused) {
        when(flags.paused(Flag.TOPUPS)).thenReturn(paused);
    }

    @Test
    void withoutKeysItOpensOnlyWhileTopUpsArePaused() {
        when(razorpay.enabled()).thenReturn(false);

        topUpsPaused(false);
        assertThat(requirement.missing(india(false), false))
                .contains("Razorpay's keys aren't set: pause top-ups to open it on free credit only.");

        topUpsPaused(true);
        assertThat(requirement.missing(india(false), false)).isEmpty();
    }

    @Test
    void withKeysItOpensWhateverTopUpsAre() {
        when(razorpay.enabled()).thenReturn(true);
        topUpsPaused(false);

        assertThat(requirement.missing(india(false), false)).isEmpty();
        assertThat(requirement.limit(india(true), false)).isEmpty();
    }

    @Test
    void openWithoutKeysItIsFreeCreditOnlyAndTopUpsCantRunAgain() {
        when(razorpay.enabled()).thenReturn(false);
        when(markets.all()).thenReturn(List.of(india(true)));

        assertThat(requirement.limit(india(true), false)).contains("Free credit only");
        assertThat(requirement.missing(Flag.TOPUPS))
                .contains("Top-ups stay paused until Razorpay's keys are set: a country is open on free credit only.");
        // Only top-ups: payouts are the payouts module's, and the rest aren't about money taken.
        assertThat(requirement.missing(Flag.PAYOUTS_SEND)).isEmpty();
        assertThat(requirement.missing(Flag.BOOKINGS_NEW)).isEmpty();
    }

    @Test
    void topUpsRunAgainOnceTheKeysAreSetOrNoCountryIsOpenWithoutThem() {
        when(razorpay.enabled()).thenReturn(false);
        when(markets.all()).thenReturn(List.of(india(false)));
        assertThat(requirement.missing(Flag.TOPUPS)).isEmpty();

        when(razorpay.enabled()).thenReturn(true);
        when(markets.all()).thenReturn(List.of(india(true)));
        assertThat(requirement.missing(Flag.TOPUPS)).isEmpty();
    }

    @Test
    void hostingIsNotItsToSay() {
        when(razorpay.enabled()).thenReturn(false);
        topUpsPaused(false);

        assertThat(requirement.missing(india(false), true)).isEmpty();
        assertThat(requirement.limit(india(true), true)).isEqualTo(Optional.empty());
    }
}
