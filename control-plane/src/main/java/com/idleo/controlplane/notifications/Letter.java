package com.idleo.controlplane.notifications;

import com.idleo.controlplane.AccountProfile;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One support email (ADR 0105), from "IdleO Support": to an address, with nothing kept by the notifications module.
 *
 * @param id names it: its {@code Message-ID} is this id on the sender's domain, the same however often it's tried
 * @param link a path in the web app
 * @param replyTo where an answer to it goes; null for our address that takes no replies
 * @param automatic whether no person wrote it (an acknowledgement, a reminder), which tells other mail servers not to
 *     answer it by themselves
 * @param answering the {@code Message-ID} of the person's email this answers, so their mail program keeps the thread
 * @param evenIfBounced an admin asked to send it again to an address that had bounced
 */
public record Letter(
        String to,
        AccountProfile reader,
        UUID id,
        String title,
        String body,
        String link,
        EmailPriority priority,
        @Nullable String replyTo,
        boolean automatic,
        @Nullable String answering,
        boolean evenIfBounced) {}
