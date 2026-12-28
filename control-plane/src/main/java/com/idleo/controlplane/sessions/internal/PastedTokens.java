package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ApiProblem.FieldError;
import com.idleo.controlplane.Problem;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Catches a token pasted into a parameter or a command (ADR 0088), before anything is booked or kept: those are stored, shown
 * on the session's page and passed as plain variables, so a token belongs in Secrets. Only shapes nothing else has: a prefix
 * its maker reserves and as many characters as the maker writes.
 */
final class PastedTokens {

    /** Hugging Face, GitHub, AWS, the {@code sk-} of OpenAI, Anthropic and others, and our own keys. */
    private static final Pattern TOKEN = Pattern.compile("(?<![A-Za-z0-9])(?:"
            + "hf_[A-Za-z0-9]{30,}"
            + "|gh[opsur]_[A-Za-z0-9]{30,}"
            + "|github_pat_[A-Za-z0-9_]{30,}"
            + "|A(?:KIA|SIA)[A-Z0-9]{16}(?![A-Za-z0-9])"
            // sk- also begins ordinary hyphenated words: a key has a digit and a capital, and is long.
            + "|sk-(?=[A-Za-z0-9_-]*[0-9])(?=[A-Za-z0-9_-]*[A-Z])[A-Za-z0-9_-]{20,}"
            + "|idleo_[a-z2-7]{52}"
            + ")");

    private PastedTokens() {}

    static boolean in(String text) {
        return TOKEN.matcher(text).find();
    }

    /** Refuses parameters with a token in one, naming the parameter and never the token. */
    static void refuse(Map<String, Object> params) {
        var errors = params.entrySet().stream()
                .filter(param -> param.getValue() instanceof String text && in(text))
                .map(param -> new FieldError(
                        "params." + param.getKey(), "looks like it holds a token. Save it as a secret instead."))
                .toList();
        if (!errors.isEmpty()) {
            throw refusal(errors);
        }
    }

    private static ApiProblem refusal(List<FieldError> errors) {
        return ApiProblem.of(
                Problem.TOKEN_IN_PARAMETER,
                "This looks like it holds a token. What you type here is kept and shown with the session: take the token"
                        + " out, save it on Account, Secrets, and choose it for the job.",
                errors);
    }
}
