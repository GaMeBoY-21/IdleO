package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** A browser in plain words, and what makes two sign-ins the same kind of device. */
class SignInDeviceTests {

    private static final String CHROME =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%s.0.0.0 Safari/537.36";

    private static String name(String userAgent) {
        return SignInDevice.of(userAgent).name();
    }

    @Test
    void aBrowserIsNamedInPlainWords() {
        assertThat(name(CHROME.formatted("142"))).isEqualTo("Chrome on Windows");
        assertThat(name(CHROME.formatted("142") + " Edg/142.0.0.0")).isEqualTo("Edge on Windows");
        assertThat(name("Mozilla/5.0 (X11; Linux x86_64; rv:145.0) Gecko/20100101 Firefox/145.0"))
                .isEqualTo("Firefox on Linux");
        assertThat(name("curl/8.9")).isEqualTo("A browser");
    }

    @Test
    void anUpdateChangesTheHashButNotTheFamily() {
        var before = SignInDevice.of(CHROME.formatted("142"));
        var after = SignInDevice.of(CHROME.formatted("143"));
        assertThat(after.hash()).isNotEqualTo(before.hash());
        assertThat(after.family()).isEqualTo(before.family());
        assertThat(SignInDevice.of(CHROME.formatted("143") + " Edg/143.0.0.0").family())
                .isNotEqualTo(before.family());
    }
}
