package com.idleo.controlplane.agentgateway.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.CurrentUser;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** A host page's presence history (ADR 0056): its changes over the 90 days kept, and how often it reconnected. */
@RestController
@ConditionalOnWebApplication
class AdminPresenceController {

    private static final Duration KEPT = Duration.ofDays(90);
    private static final int SHOWN = 500;

    private final PresenceHistory history;
    private final Clock clock;
    private final AccountProfiles profiles;

    AdminPresenceController(PresenceHistory history, Clock clock, AccountProfiles profiles) {
        this.profiles = profiles;
        this.history = history;
        this.clock = clock;
    }

    /** One change: {@code online} (a stream opened), {@code offline} or {@code unknown} (presence couldn't be read). */
    record AdminPresenceChange(String state, Instant at) {}

    /** How many streams the host opened on a day, in the admin's time zone: one is a day without a reconnect. */
    record AdminPresenceDay(LocalDate day, long opened) {}

    /** @param changes newest first, at most 500 */
    record AdminPresenceHistory(List<AdminPresenceChange> changes, List<AdminPresenceDay> days) {}

    @RequiresPermission(AdminPermission.HOSTS_READ)
    @GetMapping("/admin/v1/hosts/{id}/presence")
    AdminPresenceHistory presence(@AuthenticationPrincipal CurrentUser admin, @PathVariable UUID id) {
        var from = clock.instant().minus(KEPT);
        return new AdminPresenceHistory(
                history.changes(id, from, SHOWN).stream()
                        .map(change -> new AdminPresenceChange(change.state().db(), change.at()))
                        .toList(),
                history.reconnects(id, from, profiles.of(admin.id()).zone()).stream()
                        .map(day -> new AdminPresenceDay(day.day(), day.opened()))
                        .toList());
    }
}
