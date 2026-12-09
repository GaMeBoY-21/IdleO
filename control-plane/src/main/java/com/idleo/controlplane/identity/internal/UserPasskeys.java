package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.WebOrigins;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * A person's passkeys (ADR 0068): never a way to sign in (Identity Platform has none, and we don't issue sign-in tokens),
 * only a faster, unphishable fresh sign-in before what needs one ({@link FreshSignInCheck}). Made and used on the renter
 * app's and the host site's pages ({@code web.allowed-origins}), on the same relying party id as the console's, but in
 * tables of their own: a person's passkey is never an admin's second factor.
 */
@Service
@ConditionalOnWebApplication
class UserPasskeys extends Passkeys {

    UserPasskeys(JdbcClient jdbc, IdGenerator ids, Clock clock, AdminProperties properties, Environment environment) {
        super(
                jdbc,
                ids,
                clock,
                properties.passkeys(),
                WebOrigins.of(environment).sites(),
                "identity.user_passkeys",
                "identity.user_passkey_challenges");
    }
}
