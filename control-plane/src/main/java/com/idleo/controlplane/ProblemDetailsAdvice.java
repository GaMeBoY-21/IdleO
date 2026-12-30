package com.idleo.controlplane;

import io.opentelemetry.api.trace.Span;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.exception.SdkServiceException;

/**
 * Every error the control plane returns is an RFC 9457 problem detail ({@code application/problem+json}) whose
 * {@code type} is an entry of the {@link Problem} catalog (ADR 0019). The API's own errors arrive as {@link
 * ApiProblem}; Spring MVC's, such as malformed JSON, 404 and 405, come from {@link ResponseEntityExceptionHandler}
 * and keep their status, with the catalog's type and title; security's 401 and 403 arrive through {@link
 * ProblemDetailsSecurityHandler}; anything unexpected becomes a 500 {@code internal-error} that never reveals the
 * exception's message or stack trace. Those are logged, not returned. This is the one place a problem detail is
 * built.
 */
@RestControllerAdvice
class ProblemDetailsAdvice extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsAdvice.class);

    @ExceptionHandler(ApiProblem.class)
    ResponseEntity<ProblemDetail> problem(ApiProblem exception) {
        var problem = detail(exception.problem(), exception.problem().status(), exception.detail());
        exception.properties().forEach(problem::setProperty);
        var response = ResponseEntity.status(problem.getStatus());
        exception
                .retryAfter()
                .ifPresent(wait -> response.header(
                        HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, (wait.toMillis() + 999) / 1000))));
        return response.body(problem);
    }

    @ExceptionHandler(AuthenticationException.class)
    ProblemDetail unauthorized(AuthenticationException exception) {
        var detail = exception instanceof OAuth2AuthenticationException
                ? "The bearer token is invalid or has expired."
                : "Authentication is required.";
        return detail(Problem.UNAUTHENTICATED, Problem.UNAUTHENTICATED.status(), detail);
    }

    /** We couldn't check the token (the provider's keys didn't come): our failure, never "sign in again". */
    @ExceptionHandler(AuthenticationServiceException.class)
    ProblemDetail couldNotAuthenticate(AuthenticationServiceException exception) {
        return unexpected(exception);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail forbidden(AccessDeniedException exception) {
        // Only a ClientAccessDeniedException carries a message written for the client.
        if (exception instanceof ClientAccessDeniedException forClient) {
            return detail(forClient.problem(), forClient.problem().status(), forClient.getMessage());
        }
        return detail(Problem.ACCESS_DENIED, Problem.ACCESS_DENIED.status(), "Access is denied.");
    }

    /**
     * Object storage that can't be reached, or answers with its own server error (ADR 0036): a 503 the page shows in
     * plain words, never a 500. Storage isn't part of readiness, so the instance keeps serving everything else; the
     * storage-unreachable alert says so. Any other storage answer is a bug, as before.
     */
    @ExceptionHandler(SdkException.class)
    ResponseEntity<ProblemDetail> storage(SdkException exception) {
        boolean unreachable = exception instanceof SdkClientException
                || (exception instanceof SdkServiceException service && service.statusCode() >= 500);
        if (!unreachable) {
            return ResponseEntity.internalServerError().body(unexpected(exception));
        }
        log.warn("Object storage can't be reached: {}", exception.getClass().getSimpleName());
        return problem(ApiProblem.of(
                        Problem.STORAGE_UNAVAILABLE, "File storage can't be reached just now. Try again in a minute.")
                .retryAfter(java.time.Duration.ofSeconds(30)));
    }

    /**
     * A query string Tomcat can't parse (a parameter with no name, say), found when a handler reads its parameters: the
     * client's mistake, like a body that can't be read.
     */
    @ExceptionHandler(org.apache.tomcat.util.http.InvalidParameterException.class)
    ProblemDetail unreadableQuery() {
        return detail(Problem.MALFORMED_REQUEST, Problem.MALFORMED_REQUEST.status(), "The query string can't be read.");
    }

    /**
     * A header whose value has characters HTTP doesn't allow (control characters, or bytes past ASCII): Spring
     * Security's firewall refuses it when the header is first read, which may be inside a handler. The client's mistake,
     * so a 400, never a 500.
     */
    @ExceptionHandler(org.springframework.security.web.firewall.RequestRejectedException.class)
    ProblemDetail rejected(org.springframework.security.web.firewall.RequestRejectedException exception) {
        return detail(
                Problem.MALFORMED_REQUEST,
                Problem.MALFORMED_REQUEST.status(),
                "A header has characters that HTTP doesn't allow.");
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception exception) {
        log.error("Unhandled exception", exception);
        return internalError();
    }

    /**
     * A body that can't be read is a 400 {@code malformed-request}; but one refused only for text the API can't take
     * (RequestText) names its field, such as {@code files[0].path}, as any other invalid field does.
     */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException exception, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (exception.getCause() instanceof tools.jackson.databind.exc.InvalidFormatException refused
                && refused.getOriginalMessage() != null
                && refused.getOriginalMessage().contains(RequestText.UNREADABLE)) {
            var field = new StringBuilder();
            for (var step : refused.getPath()) {
                if (step.getPropertyName() != null) {
                    field.append(field.isEmpty() ? "" : ".").append(step.getPropertyName());
                } else if (step.getIndex() >= 0) {
                    field.append('[').append(step.getIndex()).append(']');
                }
            }
            return ResponseEntity.badRequest()
                    .body(problem(ApiProblem.invalid(
                                    field.isEmpty() ? "body" : field.toString(),
                                    "can't hold a NUL character or half of a surrogate pair."))
                            .getBody());
        }
        return super.handleHttpMessageNotReadable(exception, headers, status, request);
    }

    /** A 400 for invalid fields names each field and what's wrong with it. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        var problem = exception.getBody();
        problem.setDetail("The request has invalid fields.");
        problem.setProperty(
                "errors",
                exception.getFieldErrors().stream()
                        .map(error -> Map.of(
                                "field",
                                error.getField(),
                                "detail",
                                Objects.requireNonNullElse(error.getDefaultMessage(), "is invalid")))
                        .toList());
        return handleExceptionInternal(exception, problem, headers, status, request);
    }

    /**
     * Every error Spring MVC handles gets the catalog's type and title for what went wrong, keeping the status
     * Spring chose. Server errors keep nothing of the exception.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception,
            @Nullable Object body,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        if (status.is5xxServerError()) {
            log.error("Spring MVC failed a request", exception);
            var problem = internalError();
            problem.setStatus(status.value());
            return super.handleExceptionInternal(exception, problem, headers, status, request);
        }
        var catalog = forSpring(exception, status);
        var problem = body instanceof ProblemDetail given ? given : ProblemDetail.forStatus(status);
        problem.setType(catalog.type());
        problem.setTitle(catalog.title());
        return super.handleExceptionInternal(exception, problem, headers, status, request);
    }

    /** The catalog entry for one of Spring MVC's own client errors. */
    static Problem forSpring(Exception exception, HttpStatusCode status) {
        return switch (exception) {
            case MethodArgumentNotValidException _ -> Problem.VALIDATION_FAILED;
            case HandlerMethodValidationException _ -> Problem.VALIDATION_FAILED;
            case HttpRequestMethodNotSupportedException _ -> Problem.METHOD_NOT_ALLOWED;
            case HttpMediaTypeNotAcceptableException _ -> Problem.NOT_ACCEPTABLE;
            case HttpMediaTypeNotSupportedException _ -> Problem.UNSUPPORTED_MEDIA_TYPE;
            case NoResourceFoundException _ -> Problem.NOT_FOUND;
            case NoHandlerFoundException _ -> Problem.NOT_FOUND;
            case HttpMessageNotReadableException _ -> Problem.MALFORMED_REQUEST;
            case ServletRequestBindingException _ -> Problem.MALFORMED_REQUEST;
            case TypeMismatchException _ -> Problem.MALFORMED_REQUEST;
            default -> byStatus(status);
        };
    }

    /** Anything else Spring MVC reports: the entry with the same status, or a malformed request. */
    private static Problem byStatus(HttpStatusCode status) {
        return List.of(
                        Problem.NOT_FOUND,
                        Problem.METHOD_NOT_ALLOWED,
                        Problem.NOT_ACCEPTABLE,
                        Problem.UNSUPPORTED_MEDIA_TYPE)
                .stream()
                .filter(problem -> problem.status().value() == status.value())
                .findFirst()
                .orElse(Problem.MALFORMED_REQUEST);
    }

    private static ProblemDetail internalError() {
        return detail(
                Problem.INTERNAL_ERROR,
                Problem.INTERNAL_ERROR.status(),
                "Something failed on our side. Try again; if it keeps failing, tell us when it happened.");
    }

    private static ProblemDetail detail(Problem problem, HttpStatusCode status, String detail) {
        var body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setType(problem.type());
        body.setTitle(problem.title());
        // Ours to find in the traces: a bug report sends the last one back (ADR 0106). Never on a refusal of ours (a
        // pause is one), where another person's thing and no thing at all must read the same.
        var trace = Span.current().getSpanContext();
        if (problem == Problem.INTERNAL_ERROR && trace.isValid()) {
            body.setProperty("reference", trace.getTraceId());
        }
        return body;
    }
}
