/**
 * The messaging module (ADR 0078). Owns: the conversations between renters and hosts, what's in them, who blocked whom,
 * where each side has read to, and the reports of them.
 *
 * <p>Its tables live in the {@code messaging} database schema, and no other module reads them.
 *
 * <ul>
 *   <li>One thread for each renter and host (the account that owns the laptops), opened by the sessions module's
 *       durable {@code SessionStarted}: only a session that really ran lets two people talk, so there are no cold
 *       messages. Who they were and on what GPU is asked of the sessions and hosts modules' public ports.
 *   <li>Everyone is shown as @username, through identity's {@code Usernames}; a deleted account as "Deleted account".
 *       A rename ({@code UsernameChanged}) puts "now @newname" in each of the account's threads, once.
 *   <li>Text only, up to 2,000 characters; anything that looks like contact details or a way to pay
 *       ({@code identity.ContactHandles}) is refused before it's sent, and the sender edits it.
 *   <li>Sending is behind the {@code messages} kill switch and refused in maintenance mode; limited per sender, per
 *       thread and per day, more tightly for an account under a week old.
 *   <li>{@code MessageSent} goes through the outbox with the message. Unread messages are emailed at most once an hour a
 *       thread ({@code MessagesWaiting}, sent by the notifications module).
 *   <li>Reports are a work queue, due in a day; an admin reads a thread only through a report, and every read is
 *       audited with its reason. Threads are kept two years after their last message.
 * </ul>
 */
@ApplicationModule
package com.idleo.controlplane.messaging;

import org.springframework.modulith.ApplicationModule;
