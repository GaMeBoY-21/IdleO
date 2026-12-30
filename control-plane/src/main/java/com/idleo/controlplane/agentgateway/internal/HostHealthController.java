package com.idleo.controlplane.agentgateway.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HostHealthController {

    private final HostOwners owners;
    private final HealthDays days;

    HostHealthController(HostOwners owners, HealthDays days) {
        this.owners = owners;
        this.days = days;
    }

    /** @param days the last 30 days it was heard from, oldest first, today as it stands */
    record HostHealthHistory(List<HealthDays.HealthDay> days) {}

    /** How one of the owner's laptops did over the last 30 days; its newest measurement comes with the laptop. */
    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping("/v1/hosts/{id}/health")
    HostHealthHistory health(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        if (owners.ownedBy(user.id()).stream().noneMatch(host -> host.id().equals(id))) {
            throw ApiProblem.of(Problem.NOT_FOUND, "No such host.");
        }
        return new HostHealthHistory(days.days(id));
    }
}
