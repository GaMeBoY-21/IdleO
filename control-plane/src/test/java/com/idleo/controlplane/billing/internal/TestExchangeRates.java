package com.idleo.controlplane.billing.internal;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationContext;

/** Today's rates for a test that books across currencies: one euro is $1.10, ₹95.00, ¥160 or 0.415 Bahraini dinars. */
public final class TestExchangeRates {

    private TestExchangeRates() {}

    public static void keep(ApplicationContext context) {
        keep(context, "test", "95");
    }

    /** The same day's rates again, published since, with the rupee at {@code inr} to the euro: what's booked keeps its own. */
    public static void change(ApplicationContext context, String inr) {
        keep(context, "test-" + UUID.randomUUID(), inr);
    }

    private static void keep(ApplicationContext context, String source, String inr) {
        context.getBean(ReferenceRates.class)
                .keep(
                        source,
                        LocalDate.ofInstant(context.getBean(Clock.class).instant(), ZoneOffset.UTC),
                        Map.of(
                                "USD", new BigDecimal("1.10"),
                                "INR", new BigDecimal(inr),
                                "JPY", new BigDecimal("160"),
                                "BHD", new BigDecimal("0.415")));
    }
}
