package com.idleo.controlplane.sessions.internal;

/** The session states: six working, five final. */
enum SessionState {
    REQUESTED,
    MATCHED,
    PROVISIONING,
    RUNNING,
    HOST_LOST,
    FINISHING,
    CANCELLED(true),
    NO_HOST_FREE(true),
    FAILED(true),
    COMPLETED(true),
    ENDED_REFUNDED(true);

    final boolean isFinal;

    SessionState() {
        this(false);
    }

    SessionState(boolean isFinal) {
        this.isFinal = isFinal;
    }

    /** The final states' names, for a query. */
    static java.util.List<String> finalNames() {
        return java.util.Arrays.stream(values())
                .filter(state -> state.isFinal)
                .map(Enum::name)
                .toList();
    }
}
