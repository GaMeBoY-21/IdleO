package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.AdminListScope;
import com.idleo.controlplane.AdminListing;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Support's lists, for the console's exports and saved views (ADR 0052). */
@Configuration(proxyBeanMethods = false)
class SupportListings {

    @Bean
    AdminListing broadcastsListing() {
        return Broadcasts.LIST;
    }

    @Bean
    AdminListing ticketsListing() {
        return AdminTicketsController.LIST;
    }

    @Bean
    AdminListing bugsListing() {
        return AdminBugsController.LIST;
    }

    /** The tickets' file is narrowed as their screen is (ADR 0106). */
    @Bean
    AdminListScope ticketsScope(Tickets tickets) {
        return new AdminListScope() {
            @Override
            public String list() {
                return AdminTicketsController.LIST.name();
            }

            @Override
            public Map<String, Object> forAdmin(UUID admin) {
                return tickets.seesSecurity(admin) ? Map.of() : Map.of("noSecurity", "yes");
            }
        };
    }
}
