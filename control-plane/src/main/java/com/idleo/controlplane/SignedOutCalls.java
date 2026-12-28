package com.idleo.controlplane;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * The calls that need no sign-in, the one list of them: the security configuration lets exactly these through, and the API
 * contract marks exactly these ({@link ApiContract}), so what the contract says can't drift from what the server does.
 */
public final class SignedOutCalls implements RequestMatcher {

    /**
     * One call.
     *
     * @param path its route's pattern, such as {@code /v1/cli-logins/{id}/token}
     * @param knowsWhoAsks it also takes a signed-in person, and does more for them
     */
    public record Call(HttpMethod method, String path, boolean knowsWhoAsks) {

        public static Call of(HttpMethod method, String path) {
            return new Call(method, path, false);
        }

        public static Call signedInOrNot(HttpMethod method, String path) {
            return new Call(method, path, true);
        }
    }

    private final List<Call> calls;
    private final RequestMatcher matcher;

    public SignedOutCalls(List<Call> calls) {
        this.calls = List.copyOf(calls);
        var paths = PathPatternRequestMatcher.withDefaults();
        this.matcher = new OrRequestMatcher(this.calls.stream()
                .map(call -> (RequestMatcher) paths.matcher(call.method(), call.path()))
                .toList());
    }

    public List<Call> calls() {
        return calls;
    }

    /** Whether this route takes no credential at all: signed in or not, it answers the same. */
    public boolean needsNoOne(HttpMethod method, String path) {
        return calls.contains(Call.of(method, path));
    }

    @Override
    public boolean matches(HttpServletRequest request) {
        return matcher.matches(request);
    }
}
