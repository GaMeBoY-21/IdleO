package com.idleo.controlplane.identity;

import java.util.UUID;

/**
 * A port the identity module declares and the notifications module implements (ADR 0084): the email with a sign-in code.
 * Notifications already depends on identity, so this keeps the dependency one way, as {@link EmailDeliverability} does.
 */
public interface SignInCodeEmails {

    /**
     * Sends the code now, and returns once the mail server has it: someone is waiting. It's kept nowhere, being a secret.
     * Throws when the mail server didn't take it.
     *
     * @param messageId names the email, once
     * @param minutes how long the code works
     */
    void send(String to, String code, UUID messageId, long minutes);
}
