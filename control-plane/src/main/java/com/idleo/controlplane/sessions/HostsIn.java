package com.idleo.controlplane.sessions;

import com.idleo.controlplane.Countries;

/**
 * Where a renter lets their session run, and so where their data goes (ADR 0066). The scheduler reads each host's country to
 * keep to it; no renter is told which country a host is in.
 */
public enum HostsIn {
    ANYWHERE("anywhere"),
    MY_COUNTRY("my-country"),
    EU("eu");

    private final String code;

    HostsIn(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static HostsIn of(String code) {
        for (var value : values()) {
            if (value.code.equals(code)) {
                return value;
            }
        }
        throw new IllegalArgumentException("hosts are in anywhere, my-country or eu, not " + code);
    }

    /** Whether a host in {@code hostCountry} may run a session of a renter in {@code renterCountry}. */
    public boolean allows(String hostCountry, String renterCountry) {
        return switch (this) {
            case ANYWHERE -> true;
            case MY_COUNTRY -> hostCountry.equals(renterCountry);
            case EU -> Countries.EU.contains(hostCountry);
        };
    }
}
