package com.idleo.controlplane;

import java.util.Optional;

/**
 * What has to be true before a paused {@link Flag} runs again, which the module that knows checks (ADR 0056, ADR 0066): a
 * country open on free credit only, with no keys for whoever takes its payments, keeps top-ups paused, and one open with
 * nobody set up to pay its hosts keeps payouts paused. The flags module asks every one before a flag runs again, whether
 * an admin asked, another approved, or its time was up.
 */
public interface ResumeRequirement {

    /** Why {@code flag} can't run again yet, in a sentence for an admin; empty when nothing here stops it. */
    Optional<String> missing(Flag flag);
}
