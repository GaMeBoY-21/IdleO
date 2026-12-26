package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ClientAccessDeniedException;
import com.idleo.controlplane.SignedOutCalls;
import com.idleo.controlplane.identity.SecurityLog;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * What the application's security configuration needs from the identity module, as plain Spring
 * Security beans, so the shared security code never depends on this module.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
class IdentitySecurityConfiguration {

    private static final Logger log = LoggerFactory.getLogger(IdentitySecurityConfiguration.class);

    /**
     * The calls that need no sign-in: starting a CLI sign-in and polling it (ADR 0025), whose poll token is its own
     * credential, the public pages' availability (ADR 0029), the Windows app's release and its setup program's
     * measurements (ADR 0034), the email provider's signed webhook and real visits' vitals (ADR 0036).
     */
    @Bean
    SignedOutCalls signedOutCalls() {
        return new SignedOutCalls(List.of(
                SignedOutCalls.Call.signedInOrNot(HttpMethod.POST, "/v1/public/phone-codes"),
                // A sign-in code by email, and typing it (ADR 0084); signed in, it adds the email to the account.
                SignedOutCalls.Call.signedInOrNot(HttpMethod.POST, "/v1/public/email-codes"),
                SignedOutCalls.Call.signedInOrNot(HttpMethod.POST, "/v1/public/email-codes/{id}/confirm"),
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/cli-logins"),
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/cli-logins/{id}/token"),
                // A host's agent asking to be linked, and polling for its ticket (ADR 0032): its poll token is its
                // proof.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/host-links"),
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/host-links/{id}/ticket"),
                SignedOutCalls.Call.of(HttpMethod.GET, "/v1/public/availability"),
                // The Windows app's latest release and its download, for the setup app and the Download buttons.
                SignedOutCalls.Call.of(HttpMethod.GET, "/v1/agent-releases/latest"),
                SignedOutCalls.Call.of(HttpMethod.GET, "/v1/agent-releases/latest/setup"),
                // The setup app's measurements, under an install id it makes, before anyone has signed in.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/host-installs/{installId}/events"),
                // The email provider's bounces and complaints (ADR 0036): its signature is its proof.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/email-events/resend"),
                // Razorpay's webhooks (ADR 0039): X-Razorpay-Signature is its proof.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/payments/razorpay/webhook"),
                // Stripe's payment webhooks (ADR 0066): Stripe-Signature is its proof.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/payments/stripe/webhook"),
                // RazorpayX's webhooks (ADR 0040): X-Razorpay-Signature under its own secret is its proof.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/payouts/razorpayx/webhook"),
                // Stripe's about hosts' connected accounts (ADR 0066): Stripe-Signature under its own secret is its
                // proof.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/payouts/stripe/webhook"),
                // What real visits meet, sent by the pages with navigator.sendBeacon, which carries no token (ADR
                // 0036).
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/vitals"),
                // Cancelling a scheduled deletion from its email's link (ADR 0037): the link's token is its proof.
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/deletion-requests/{id}/cancel"),
                // The Contact page, signed in or not (ADR 0037): limited per address, and refused when it's a machine.
                SignedOutCalls.Call.signedInOrNot(HttpMethod.POST, "/v1/support/tickets"),
                SignedOutCalls.Call.of(HttpMethod.GET, "/v1/public/contact"),
                // What's paused and whether IdleO is in maintenance, for the app's banner and the website's status
                // line (ADR 0056).
                SignedOutCalls.Call.of(HttpMethod.GET, "/v1/public/status"),
                // Which countries are open, and an email address to tell when one is (ADR 0066): limited per address.
                SignedOutCalls.Call.of(HttpMethod.GET, "/v1/public/markets"),
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/public/country-waitlist"),
                SignedOutCalls.Call.of(HttpMethod.POST, "/v1/public/country-waitlist/leave")));
    }

    /**
     * The one place a bearer value is decided (ADR 0025): one starting {@code idleo_} is checked as an API key,
     * anything else as an ID token, with one decoder per trusted issuer, each with its own audience. A value that
     * doesn't verify goes in the security log (ADR 0037) before its 401.
     */
    @Bean
    AuthenticationManagerResolver<HttpServletRequest> bearerAuthenticationManagerResolver(
            IdTokenAuthentication idTokens, ApiKeyAuthentication apiKeys, SecurityLog security) {
        var tokens = idTokens.resolver();
        return request -> {
            var key = isApiKey(request);
            AuthenticationManager manager = key ? apiKeys : tokens.resolve(request);
            return authentication -> {
                try {
                    return manager.authenticate(authentication);
                } catch (AuthenticationException failed) {
                    recordFailure(security, key, failed);
                    throw failed;
                }
            };
        };
    }

    /** A failed sign-in, by how it failed; never in the way of the 401 it becomes. */
    private static void recordFailure(SecurityLog security, boolean key, AuthenticationException failed) {
        var expired =
                String.valueOf(failed.getMessage()).toLowerCase(Locale.ROOT).contains("expired");
        try {
            security.record(SecurityLog.Kind.SIGN_IN_FAILED, null, key ? "api_key" : expired ? "expired" : "invalid");
        } catch (RuntimeException unrecorded) {
            log.warn(
                    "A failed sign-in couldn't be recorded: {}",
                    unrecorded.getClass().getSimpleName());
        }
    }

    static boolean isApiKey(HttpServletRequest request) {
        var header = request.getHeader(HttpHeaders.AUTHORIZATION);
        return header != null
                && header.regionMatches(true, 0, BEARER, 0, BEARER.length())
                && ApiKeySecrets.looksLikeKey(header.substring(BEARER.length()));
    }

    private static final String BEARER = "Bearer ";

    /**
     * Grants access only to a signed-in user. Anonymous requests are denied (and get a 401). A valid token whose
     * account is suspended, or whose email isn't verified, gets a 403 that says why. Which calls a waiting user or an
     * API key may make depends on the call, so it is decided after routing, on the handler reached, by {@link
     * AccessRules}: never here, where only the path's spelling is known.
     */
    @Bean
    AuthorizationManager<RequestAuthorizationContext> activeUserAuthorization() {
        return (authentication, context) -> {
            if (authentication.get() instanceof IdentityAuthenticationToken token) {
                token.denial().ifPresent(denial -> {
                    throw new ClientAccessDeniedException(denial.problem(), denial.message());
                });
                return new AuthorizationDecision(true);
            }
            return new AuthorizationDecision(false);
        };
    }
}
