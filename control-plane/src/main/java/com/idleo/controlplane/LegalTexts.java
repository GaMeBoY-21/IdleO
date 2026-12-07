package com.idleo.controlplane;

import java.util.Map;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Each set of legal pages (ADR 0066): the Terms, the privacy notice, the host terms and the refund policy in force in the
 * markets that use it, by version. A version with "draft" in it isn't a lawyer's text yet: no country opens on one, and the
 * prod profile refuses to start with one in an open country.
 */
@ConfigurationProperties("legal")
public record LegalTexts(Map<String, TextSet> texts) {

    public record TextSet(
            String termsVersion, String privacyVersion, String hostTermsVersion, String refundPolicyVersion) {

        public boolean draft() {
            return java.util.stream.Stream.of(termsVersion, privacyVersion, hostTermsVersion, refundPolicyVersion)
                    .anyMatch(version -> version == null || version.isBlank() || version.contains("draft"));
        }
    }

    public LegalTexts {
        texts = texts == null ? Map.of() : Map.copyOf(texts);
    }

    public Optional<TextSet> set(String name) {
        return Optional.ofNullable(texts.get(name));
    }
}
