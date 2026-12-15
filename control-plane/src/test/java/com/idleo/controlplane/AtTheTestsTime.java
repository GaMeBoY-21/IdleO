package com.idleo.controlplane;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * Before every test, {@link TestTime} reads the clock the test's own application runs on (its {@link IdTokenClock}:
 * the test clock, which an earlier test may have moved), so the helpers' tokens and rows carry that time, never the
 * real time beside it. Several contexts share the helpers, so it's set for each test, from its own context, and put
 * back after.
 */
public final class AtTheTestsTime implements BeforeEachCallback, AfterEachCallback {

    @Override
    public void beforeEach(ExtensionContext context) {
        TestTime.use(SpringExtension.getApplicationContext(context)
                .getBean(IdTokenClock.class)
                .clock());
    }

    @Override
    public void afterEach(ExtensionContext context) {
        TestTime.reset();
    }
}
