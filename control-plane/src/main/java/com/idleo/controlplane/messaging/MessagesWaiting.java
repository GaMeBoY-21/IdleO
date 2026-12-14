package com.idleo.controlplane.messaging;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Someone has messages they haven't read for a while (ADR 0078), for the notifications module to email: at most once an
 * hour for each thread. Durable.
 *
 * @param from the other side's username; null when their account was deleted
 * @param unread how many are waiting in the thread
 * @param firstUnread the oldest of them, so each email is made once
 * @param toHost whether the recipient is the thread's host, who reads it on the host site
 */
public record MessagesWaiting(
        UUID recipientId, UUID threadId, @Nullable String from, int unread, UUID firstUnread, boolean toHost) {}
