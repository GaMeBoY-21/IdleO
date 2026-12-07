package com.idleo.controlplane;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Answers a failure in a filter as one in a controller is answered ({@link ProblemDetailsAdvice}). Signing a request in reads
 * the database, before any controller: left to the container, a database that didn't answer was forwarded to {@code /error},
 * which needs a sign-in, so the answer was 401, and the app signed the person out for our trouble.
 */
@Component
@ConditionalOnWebApplication
class FilterFailures extends OncePerRequestFilter implements Ordered {

    private final HandlerExceptionResolver resolver;

    /** Lazy: the server makes its filters as it starts, before anything of Spring MVC's should be. */
    FilterFailures(@Lazy @Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        this.resolver = resolver;
    }

    /** Just outside Spring Security's filters, inside the one that measures the request. */
    @Override
    public int getOrder() {
        return SecurityFilterProperties.DEFAULT_FILTER_ORDER - 1;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (RuntimeException failure) {
            if (response.isCommitted() || resolver.resolveException(request, response, null, failure) == null) {
                throw failure;
            }
        }
    }
}
