package com.idleo.controlplane;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * Every error's title, detail and fields in the language the caller asked for (ADR 0066), as it's written. {@code
 * Accept-Language} is the account's language, which the app sends; a client reads {@code type}, which never changes.
 */
@RestControllerAdvice
class ProblemWords implements ResponseBodyAdvice<Object> {

    private final Words words;

    ProblemWords(Words words) {
        this.words = words;
    }

    @Override
    public boolean supports(MethodParameter returned, Class<? extends HttpMessageConverter<?>> converter) {
        return !words.languages().isEmpty();
    }

    @Override
    public @Nullable Object beforeBodyWrite(
            @Nullable Object body,
            MethodParameter returned,
            MediaType type,
            Class<? extends HttpMessageConverter<?>> converter,
            ServerHttpRequest request,
            ServerHttpResponse response) {
        if (body instanceof ProblemDetail problem) {
            var asked = asked(request.getHeaders());
            translate(problem, asked);
            response.getHeaders().setContentLanguage(asked);
            response.getHeaders().add(HttpHeaders.VARY, HttpHeaders.ACCEPT_LANGUAGE);
        }
        return body;
    }

    private Locale asked(HttpHeaders headers) {
        try {
            var ranges = headers.getAcceptLanguage();
            var found = ranges.isEmpty()
                    ? null
                    : Locale.lookup(
                            ranges,
                            java.util.stream.Stream.concat(words.languages().stream(), java.util.stream.Stream.of("en"))
                                    .map(Locale::forLanguageTag)
                                    .toList());
            return found == null ? Locale.ENGLISH : found;
        } catch (IllegalArgumentException unreadable) {
            return Locale.ENGLISH;
        }
    }

    void translate(ProblemDetail problem, Locale reader) {
        if (problem.getTitle() != null) {
            problem.setTitle(words.in(reader, problem.getTitle()));
        }
        if (problem.getDetail() != null) {
            problem.setDetail(words.in(reader, problem.getDetail()));
        }
        var properties = problem.getProperties();
        if (properties != null && properties.get("errors") instanceof List<?> errors) {
            problem.setProperty(
                    "errors", errors.stream().map(error -> field(error, reader)).toList());
        }
    }

    private Object field(Object error, Locale reader) {
        if (error instanceof ApiProblem.FieldError(var name, var detail)) {
            return new ApiProblem.FieldError(name, words.in(reader, detail));
        }
        if (error instanceof Map<?, ?> map && map.get("detail") instanceof String detail) {
            var translated = new LinkedHashMap<Object, Object>(map);
            translated.put("detail", words.in(reader, detail));
            return translated;
        }
        return error;
    }
}
