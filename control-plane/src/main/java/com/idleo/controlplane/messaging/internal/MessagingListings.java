package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.AdminListing;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Messaging's list, for the console's exports and saved views (ADR 0052). */
@Configuration(proxyBeanMethods = false)
class MessagingListings {

    @Bean
    AdminListing messageReportsListing() {
        return AdminMessageReportsController.LIST;
    }
}
