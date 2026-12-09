package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.WebOrigins;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * An admin's passkeys (ADR 0051): a second factor for the console, made and used on the admin site alone (ADR 0058), so
 * an assertion made on another site's page is refused.
 */
@Service
@ConditionalOnWebApplication
class AdminPasskeys extends Passkeys {

    AdminPasskeys(JdbcClient jdbc, IdGenerator ids, Clock clock, AdminProperties properties, Environment environment) {
        super(
                jdbc,
                ids,
                clock,
                properties.passkeys(),
                WebOrigins.of(environment).admin(),
                "identity.admin_passkeys",
                "identity.admin_passkey_challenges");
    }
}
