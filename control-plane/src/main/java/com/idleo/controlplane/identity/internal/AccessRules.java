package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ClientAccessDeniedException;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.SignedOutCalls;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.OpenToHeldAccounts;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import com.idleo.controlplane.identity.RequiresAcceptedTerms;
import com.idleo.controlplane.identity.RequiresUnlocked;
import com.idleo.controlplane.identity.SecurityLog;
import com.idleo.controlplane.identity.Side;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * The rules that depend on which call a request is, checked once, after routing, on the handler the request actually
 * reached (ADR 0024, ADR 0025): a waiting user reaches only {@link OpenToWaitingUsers} handlers, a held account (suspended
 * or banned, ADR 0038) only {@link OpenToHeldAccounts} ones, a handler marked {@link RequiresAcceptedTerms} only a person who
 * has accepted the Terms in force, a handler marked {@link RequiresUnlocked} only a person who has unlocked that side of
 * the account (ADR 0058), an account without a username only the waiting user's calls (ADR 0077), and a request made
 * with an API key is held to {@link KeyRules}. Deciding by the route, never by the spelling of the path, is what
 * makes a percent-encoded letter or a trailing slash meet the same answer as the plain path. Both fail closed: a
 * request that reaches no handler method is outside the waiting user's few calls, and is only a read for a key.
 *
 * <p>Who is calling, and whether their account is suspended, is decided before this, by Spring Security.
 */
class AccessRules implements HandlerInterceptor {

    private final NoticeAcceptances notices;
    private final URI webApp;
    private final SecurityLog security;
    private final UserSides sides;
    private final UsernameGate usernames;

    private final SignedOutCalls signedOut;

    AccessRules(
            NoticeAcceptances notices,
            URI webApp,
            SecurityLog security,
            UserSides sides,
            UsernameGate usernames,
            SignedOutCalls signedOut) {
        this.signedOut = signedOut;
        this.usernames = usernames;
        this.notices = notices;
        this.webApp = webApp;
        this.security = security;
        this.sides = sides;
    }

    /** What a person is told when a side isn't unlocked (ADR 0058). */
    static String notUnlocked(Side side) {
        return side == Side.HOSTING
                ? "Hosting isn't open for your account yet. Enter an invite code for hosting to start."
                : "Renting isn't open for your account yet. Enter an invite code for renting to start.";
    }

    static final String INVITE_REQUIRED = "Enter an invite code to use IdleO.";

    static final String USERNAME_REQUIRED = "Choose a username to use IdleO: sign in at the app and choose one there.";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // An error page renders a failure that has already been decided; it runs nothing of its own.
        if (request.getDispatcherType() == DispatcherType.ERROR) {
            return true;
        }
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof IdentityAuthenticationToken token)) {
            return true;
        }
        var route = handler instanceof HandlerMethod method ? method : null;
        if (token.isWaiting() && (route == null || !route.hasMethodAnnotation(OpenToWaitingUsers.class))) {
            throw new ClientAccessDeniedException(Problem.INVITE_REQUIRED, INVITE_REQUIRED);
        }
        if (token.isHeld() && (route == null || !route.hasMethodAnnotation(OpenToHeldAccounts.class))) {
            if (token.getPrincipal() instanceof CurrentUser user) {
                security.record(SecurityLog.Kind.SIGN_IN_REFUSED, user.id(), "suspended");
            }
            throw new ClientAccessDeniedException(Problem.ACCOUNT_SUSPENDED, SignInAuthenticationConverter.SUSPENDED);
        }
        // Every account has a username (ADR 0077): until it chooses one, only the calls that set an account up are
        // open, the ones open to a waiting user. The console's calls aren't the app's, and a path that's no route is a
        // 404. A held account keeps what's open to it (reading its standing, appealing) whether or not it has a name.
        if (token.getPrincipal() instanceof CurrentUser user
                && !token.isHeld()
                && route != null
                && !route.hasMethodAnnotation(OpenToWaitingUsers.class)
                && !isConsole(request)
                && !usernames.hasName(user.id())) {
            throw new ClientAccessDeniedException(Problem.USERNAME_REQUIRED, USERNAME_REQUIRED);
        }
        token.key()
                .flatMap(key ->
                        KeyRules.refusal(request.getMethod(), route, pathVariables(request), needsNoOne(request), key))
                .ifPresent(denial -> {
                    throw new ClientAccessDeniedException(denial.problem(), denial.message());
                });
        // After the key's own rules, so a key asking for a browser-only call is told that first.
        if (route != null
                && route.hasMethodAnnotation(RequiresAcceptedTerms.class)
                && token.getPrincipal() instanceof CurrentUser user
                && !notices.accepted(user.id())) {
            throw new ClientAccessDeniedException(Problem.TERMS_NOT_ACCEPTED, termsMessage());
        }
        // Which side of the account the call is on (ADR 0058): asked of the database only for a call that's marked.
        var needs = route == null ? null : route.getMethodAnnotation(RequiresUnlocked.class);
        if (needs != null
                && token.getPrincipal() instanceof CurrentUser user
                && !sides.of(user.id(), token.isWaiting()).contains(needs.value())) {
            throw new ClientAccessDeniedException(Problem.SIDE_NOT_UNLOCKED, notUnlocked(needs.value()));
        }
        return true;
    }

    /** Where to accept: the app's own page for it, which asks for the Terms and the privacy notice together. */
    private String termsMessage() {
        var base = webApp.toString().replaceAll("/+$", "");
        return "Accept the Terms and the privacy notice before you create anything: sign in at " + base
                + "/agree/ in a browser and accept them there, then try again.";
    }

    /** Whether the request reached one of the console's routes, by the route matched, never the path's spelling. */
    private static boolean isConsole(HttpServletRequest request) {
        return request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern
                && pattern.startsWith("/admin/");
    }

    /** Whether the route the request reached takes no credential at all. */
    private boolean needsNoOne(HttpServletRequest request) {
        return request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern
                && signedOut.needsNoOne(HttpMethod.valueOf(request.getMethod()), pattern);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> pathVariables(HttpServletRequest request) {
        var variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        return variables instanceof Map<?, ?> map ? (Map<String, String>) map : Map.of();
    }
}
