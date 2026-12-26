package com.idleo.controlplane.identity.internal;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * How a person can get into their account (ADR 0068), read from the provider's ID token, and nowhere else: the provider
 * links them, so one provider user holds every way in and keeps one {@code sub}.
 *
 * <ul>
 *   <li>{@code firebase.sign_in_provider} says how this sign-in happened. Only the providers we turned on are accepted
 *       ({@link #PROVIDERS}): Google ({@code google.com}), the account's email ({@code password}, Identity Platform's one
 *       name for a link and a password, ADR 0084) and an SMS code ({@code phone}). So {@code password} is never proof that
 *       an email was opened: only our own record of its code is ({@link EmailCodes#proved}). Anything else, an anonymous sign-in or a custom token,
 *       is refused before the token reaches an account.
 *   <li>{@code firebase.identities} lists what the account is linked to: {@code google.com}, {@code email} and {@code
 *       phone}. An account with a verified email can always be reached by a code sent to it, so the email is a way in
 *       once it's verified.
 * </ul>
 */
final class WaysIn {

    static final String GOOGLE = "google.com";
    static final String EMAIL = "password";
    static final String PHONE = "phone";

    /**
     * What {@code GET /v1/me} calls a sign-in by the account's email: a code, a link or a password, as the provider doesn't
     * say which. The name is from before there were codes and passwords; clients read it.
     */
    static final String EMAIL_METHOD = "email-link";

    /** The sign-in providers turned on in Identity Platform; a token from any other is refused. */
    static final Set<String> PROVIDERS = Set.of(GOOGLE, EMAIL, PHONE);

    private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{6,14}");

    private WaysIn() {}

    /** A way into an account, as the API and the app name it. */
    enum Way {
        GOOGLE("google"),
        EMAIL("email"),
        PHONE("phone");

        private final String code;

        Way(String code) {
            this.code = code;
        }

        String code() {
            return code;
        }

        static Way of(String code) {
            for (var way : values()) {
                if (way.code.equals(code)) {
                    return way;
                }
            }
            throw new IllegalArgumentException("no way in called " + code);
        }
    }

    static boolean isE164(@Nullable String number) {
        return number != null && E164.matcher(number).matches();
    }

    /** The token's {@code firebase.sign_in_provider}, or empty when it has none. */
    static String provider(Jwt token) {
        var firebase = token.getClaimAsMap("firebase");
        var provider = firebase == null ? null : firebase.get("sign_in_provider");
        return provider instanceof String name ? name : "";
    }

    /** What this sign-in was, as {@code GET /v1/me}'s {@code signInMethods} says it; nothing for a provider we don't know. */
    static List<String> method(String provider) {
        return switch (provider) {
            case GOOGLE -> List.of("google");
            case EMAIL -> List.of(EMAIL_METHOD);
            case PHONE -> List.of("phone");
            default -> List.of();
        };
    }

    /**
     * Every way in the token says the account has. The email counts once it's verified, whichever provider proved it;
     * Google and the phone count when the provider lists them as linked, or when this very sign-in was by them.
     */
    static Set<Way> of(Jwt token, boolean emailVerified, @Nullable String phoneNumber) {
        var ways = EnumSet.noneOf(Way.class);
        var provider = provider(token);
        var firebase = token.getClaimAsMap("firebase");
        var identities = firebase == null ? null : firebase.get("identities");
        var linked = identities instanceof Map<?, ?> map ? map.keySet() : Set.of();
        if (linked.contains(GOOGLE) || provider.equals(GOOGLE)) {
            ways.add(Way.GOOGLE);
        }
        var email = token.getClaimAsString("email");
        if (emailVerified && email != null && !email.isBlank()) {
            ways.add(Way.EMAIL);
        }
        if ((linked.contains(PHONE) || provider.equals(PHONE)) && isE164(phoneNumber)) {
            ways.add(Way.PHONE);
        }
        return ways;
    }

    /** The codes, in a fixed order, as they're stored and shown. */
    static List<String> codes(Set<Way> ways) {
        return ways.stream().sorted().map(Way::code).toList();
    }

    static Set<Way> fromCodes(@Nullable String[] codes) {
        var ways = EnumSet.noneOf(Way.class);
        if (codes != null) {
            for (var code : codes) {
                ways.add(Way.of(code.toLowerCase(Locale.ROOT)));
            }
        }
        return ways;
    }
}
