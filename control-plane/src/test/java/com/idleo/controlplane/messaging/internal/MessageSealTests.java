package com.idleo.controlplane.messaging.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A message's words sealed at rest open only on their own row (ADR 0079). */
class MessageSealTests {

    private final MessageSeal seal = new MessageSeal(
            Base64.getEncoder().encodeToString("tests-only-messaging-seal-key-32".getBytes(StandardCharsets.UTF_8)));
    private final UUID thread = UUID.randomUUID();
    private final UUID message = UUID.randomUUID();

    @Test
    void sealedWordsOpenOnTheirOwnRow() {
        var words = "Your job finished early, the log is in the session ✓";
        var sealed = seal.seal(thread, message, words);

        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("job finished");
        assertThat(seal.open(thread, message, sealed, null)).isEqualTo(words);
        assertThat(seal.seal(thread, message, words))
                .as("a fresh nonce each time")
                .isNotEqualTo(sealed);
    }

    @Test
    void sealedWordsMovedToAnotherMessageOrThreadDontOpen() {
        var sealed = seal.seal(thread, message, "Thanks, all good");

        assertThatThrownBy(() -> seal.open(thread, UUID.randomUUID(), sealed, null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> seal.open(UUID.randomUUID(), message, sealed, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tamperedWordsDontOpen() {
        var sealed = seal.seal(thread, message, "Thanks, all good");
        sealed[sealed.length - 1] ^= 1;

        assertThatThrownBy(() -> seal.open(thread, message, sealed, null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void wordsWrittenBeforeSealingAreReadAsTheyAre() {
        assertThat(seal.open(thread, message, null, "Hello")).isEqualTo("Hello");
        assertThat(seal.open(thread, message, null, null)).as("an erased line").isEmpty();
    }

    @Test
    void aSendIsKnownByAKeyedFingerprint() {
        var request = "{\"body\":\"ok\",\"sessionId\":null}";
        var another = new MessageSeal(Base64.getEncoder()
                .encodeToString("another-messaging-seal-key-32byt".getBytes(StandardCharsets.UTF_8)));

        assertThat(seal.fingerprint(request)).isEqualTo(seal.fingerprint(request));
        assertThat(seal.fingerprint(request))
                .as("without the key, the words can't be found from it")
                .isNotEqualTo(another.fingerprint(request));
    }

    @Test
    void withoutAKeyNothingIsSealed() {
        assertThatThrownBy(() -> new MessageSeal(null).seal(thread, message, "Hello"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("messaging.seal-key");
    }
}
