package com.idleo.controlplane.notifications;

import java.util.UUID;

/**
 * A notice for one person, for this module to deliver (ADR 0056): published, in a transaction, by whoever sends the same to
 * many. It's durable and retried like any event, on its own, so one person's refused email never holds up another's. Always
 * in the app, and by email when {@code email}.
 *
 * @param dedupeKey names this notice to this person, so they're told once however often it's published
 * @param link a path in the web app
 */
public record Announcement(UUID userId, String dedupeKey, String title, String body, String link, boolean email) {}
