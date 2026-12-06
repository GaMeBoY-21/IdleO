package com.idleo.controlplane.sessions;

/** Sums over every session, for figures anyone may see (ADR 0029): never anything about one session or person. */
public interface SessionTotals {

    /** How many sessions have ever started running, whatever became of them. */
    long everRun();
}
