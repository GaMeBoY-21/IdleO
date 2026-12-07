package com.idleo.controlplane.billing.internal;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.context.ApplicationContext;

/** Today's rates for a test that books across currencies: one euro is $1.10, ₹95.00, ¥160 or 0.415 Bahraini dinars. */
public final class TestExchangeRates {

    private TestExchangeRates() {}

    public static void keep(ApplicationContext context) {
        context.getBean(ReferenceRates.class)
                .keep(
                        "test",
                        LocalDate.ofInstant(context.getBean(Clock.class).instant(), ZoneOffset.UTC),
                        Map.of(
                                "USD", new BigDecimal("1.10"),
                                "INR", new BigDecimal("95"),
                                "JPY", new BigDecimal("160"),
                                "BHD", new BigDecimal("0.415")));
    }
}
