package com.idleo.controlplane.messaging.internal;

/** Which side of a thread someone is on: the renter, or the host who owns the laptops. */
enum Party {
    RENTER("renter"),
    HOST("host");

    private final String value;

    Party(String value) {
        this.value = value;
    }

    String value() {
        return value;
    }

    Party other() {
        return this == RENTER ? HOST : RENTER;
    }

    static Party of(String value) {
        return value.equals("renter") ? RENTER : HOST;
    }
}
