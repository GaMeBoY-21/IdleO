package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.OpenDuringMaintenance;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pausing, renaming and removing the signed-in user's hosts (ADR 0023). Another user's host is a 404; a host they
 * removed is a 410 {@code host-removed}.
 */
@RestController
@RequestMapping("/v1/hosts/{id}")
class HostLifecycleController {

    private final HostLifecycle lifecycle;
    private final HostViews views;

    HostLifecycleController(HostLifecycle lifecycle, HostViews views) {
        this.lifecycle = lifecycle;
        this.views = views;
    }

    /** {@code until} is a time within 7 days from now; leave it out to pause until the owner resumes. */
    record PauseRequest(@Nullable Instant until) {}

    record RenameRequest(@NotBlank @Size(max = 100) String name) {}

    /** A paused host gets no new offers; a session it's running finishes. Pausing again replaces the pause. */
    @NeedsKeyScope(KeyScope.GPU_WRITE)
    @PostMapping("/pause")
    HostViews.HostResponse pause(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) @Nullable PauseRequest request) {
        return views.view(lifecycle
                .pause(user.id(), id, request == null ? null : request.until())
                .orElseThrow(HostViews::notFound));
    }

    @NeedsKeyScope(KeyScope.GPU_WRITE)
    @PostMapping("/resume")
    HostViews.HostResponse resume(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return views.view(lifecycle.resume(user.id(), id).orElseThrow(HostViews::notFound));
    }

    /**
     * The emergency stop (ADR 0107): what's running ends now, and there are no new jobs until it's turned off. Open even
     * while the platform is in maintenance: stopping something is never gated.
     */
    @OpenDuringMaintenance
    @NeedsKeyScope(KeyScope.GPU_WRITE)
    @PostMapping("/stop")
    HostViews.HostResponse stop(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return views.view(lifecycle.emergencyStop(user.id(), id).orElseThrow(HostViews::notFound));
    }

    /** Turns the emergency stop off: the host takes jobs again. */
    @NeedsKeyScope(KeyScope.GPU_WRITE)
    @DeleteMapping("/stop")
    HostViews.HostResponse endStop(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return views.view(lifecycle.endEmergencyStop(user.id(), id).orElseThrow(HostViews::notFound));
    }

    /**
     * {@code from} is when new jobs stop, within 30 days; leave it out for now. {@code until} is when it ends by itself;
     * leave it out to end it by hand.
     */
    record MaintenanceRequest(
            @Nullable Instant from, @Nullable Instant until) {}

    /** Planned maintenance (ADR 0107). Planning again replaces it. */
    @NeedsKeyScope(KeyScope.GPU_WRITE)
    @PutMapping("/maintenance")
    HostViews.HostResponse planMaintenance(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) @Nullable MaintenanceRequest request) {
        return views.view(lifecycle
                .planMaintenance(
                        user.id(),
                        id,
                        request == null ? null : request.from(),
                        request == null ? null : request.until())
                .orElseThrow(HostViews::notFound));
    }

    @NeedsKeyScope(KeyScope.GPU_WRITE)
    @DeleteMapping("/maintenance")
    HostViews.HostResponse endMaintenance(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return views.view(lifecycle.endMaintenance(user.id(), id).orElseThrow(HostViews::notFound));
    }

    @NeedsKeyScope(KeyScope.GPU_WRITE)
    @PatchMapping
    HostViews.HostResponse rename(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody RenameRequest request) {
        return views.view(
                lifecycle.rename(user.id(), id, request.name().strip()).orElseThrow(HostViews::notFound));
    }

    /** Refused with 409 {@code host-busy} while the host runs a session. */
    @BrowserSignInOnly
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        lifecycle.remove(user.id(), id).orElseThrow(HostViews::notFound);
    }
}
