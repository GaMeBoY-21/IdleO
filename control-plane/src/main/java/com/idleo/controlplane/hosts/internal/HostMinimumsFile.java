package com.idleo.controlplane.hosts.internal;

import java.security.PublicKey;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The oldest Windows and NVIDIA drivers a laptop may host on, as the release feed carries them (ADR 0088): {@code
 * stable/host-minimums.json} and its {@code .sig}, signed with the release key like the blocklist. Only that it is such a list
 * and its version matter here: reading it is the agent's and setup's, by one rule ({@code agent/release/src/minimums.rs}).
 *
 * @param version a date, or the time the list was issued, as {@link BlocklistFile}'s
 * @param bytes the list exactly as signed, which is what agents verify again
 */
record HostMinimumsFile(String version, byte[] bytes, byte[] signature) {

    static final String KEY = ReleaseManifest.CHANNEL + "/host-minimums.json";
    static final String SIGNATURE_KEY = KEY + ".sig";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    HostMinimumsFile {
        bytes = bytes.clone();
        signature = signature.clone();
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public byte[] signature() {
        return signature.clone();
    }

    /**
     * Verifies {@code signature} over {@code bytes} with {@code publicKey}, then reads the version.
     *
     * @throws ReleaseManifest.Rejected if the signature doesn't verify, or it isn't a list of minimums
     */
    static HostMinimumsFile verify(byte[] bytes, byte[] signature, PublicKey publicKey)
            throws ReleaseManifest.Rejected {
        ReleaseManifest.verifySignature(bytes, signature, publicKey);
        if (bytes.length > BlocklistFile.MAX_BYTES) {
            throw new ReleaseManifest.Rejected("the minimums are more than " + BlocklistFile.MAX_BYTES + " bytes");
        }
        JsonNode root;
        try {
            root = JSON.readTree(bytes);
        } catch (RuntimeException e) {
            throw new ReleaseManifest.Rejected("the minimums aren't JSON");
        }
        var version = root.path("version").asString("");
        if (!BlocklistFile.isVersion(version)) {
            throw new ReleaseManifest.Rejected("the minimums have no version like 2026-12-28");
        }
        if (root.path("windows").isEmpty() || root.path("drivers").isEmpty()) {
            throw new ReleaseManifest.Rejected("the file names no Windows or no driver");
        }
        return new HostMinimumsFile(version, bytes, signature);
    }

    /** When the list was issued, by its version. */
    Instant issuedAt() {
        return version.length() > 10
                ? Instant.parse(version)
                : LocalDate.parse(version).atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
