package com.idleo.controlplane.identity.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The browser a request came from, from its {@code User-Agent}, which is never kept: only two hashes are, and the name
 * goes in the notice about a new sign-in.
 *
 * @param hash of the whole {@code User-Agent}: the same browser at the same version (ADR 0052)
 * @param family of it without any version number, so a browser's update isn't a new device
 * @param name in plain words, such as "Chrome on Windows"
 */
record SignInDevice(String hash, String family, String name) {

    /** The current request's; null outside a request, or when it doesn't say. */
    static @Nullable SignInDevice current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            var browser = attributes.getRequest().getHeader("User-Agent");
            return browser == null || browser.isBlank() ? null : of(browser);
        }
        return null;
    }

    static SignInDevice of(String userAgent) {
        return new SignInDevice(
                sha256(userAgent),
                sha256(userAgent.replaceAll("\\d[\\d._]*", "")),
                browser(userAgent) + system(userAgent));
    }

    private static String browser(String userAgent) {
        // In this order: Edge and Opera also say Chrome, and Chrome also says Safari.
        if (userAgent.contains("Edg")) {
            return "Edge";
        } else if (userAgent.contains("OPR/")) {
            return "Opera";
        } else if (userAgent.contains("Firefox/") || userAgent.contains("FxiOS/")) {
            return "Firefox";
        } else if (userAgent.contains("Chrome/") || userAgent.contains("CriOS/")) {
            return "Chrome";
        } else if (userAgent.contains("Safari/")) {
            return "Safari";
        }
        return "A browser";
    }

    private static String system(String userAgent) {
        // Phones first: Android also says Linux, and an iPhone also says Mac OS X.
        if (userAgent.contains("iPhone")) {
            return " on an iPhone";
        } else if (userAgent.contains("iPad")) {
            return " on an iPad";
        } else if (userAgent.contains("Android")) {
            return " on Android";
        } else if (userAgent.contains("Windows")) {
            return " on Windows";
        } else if (userAgent.contains("Macintosh")) {
            return " on a Mac";
        } else if (userAgent.contains("CrOS")) {
            return " on a Chromebook";
        } else if (userAgent.contains("Linux")) {
            return " on Linux";
        }
        return "";
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
