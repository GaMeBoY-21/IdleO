package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.Countries;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The country the current request's address looks like, when the edge says ({@code markets.country-header}): as rough a place as
 * there is, and the only one kept with an account's own things; the address goes in the security log alone.
 */
@Component
class RequestCountry {

    private final String header;

    RequestCountry(@Value("${markets.country-header}") String header) {
        this.header = header;
    }

    @Nullable
    String current() {
        if (header.isBlank()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return null;
        }
        var value = attributes.getRequest().getHeader(header);
        return value != null && Countries.ALL.contains(value) ? value : null;
    }
}
