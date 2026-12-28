package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The GPU a renter wants to be told about once one is free (ADR 0087): in the app and by email, once. */
@RestController
@RequestMapping("/v1/gpu-wait")
class GpuWaitController {

    private final GpuWaits waits;

    GpuWaitController(GpuWaits waits) {
        this.waits = waits;
    }

    /**
     * @param gpuMemoryMb the least GPU memory it may have
     * @param maxPricePerHour the most it may cost an hour, in minor units of the renter's currency; any price when left out
     */
    record GpuWaitRequest(
            @NotNull @Min(1) @Max(1_000_000) Integer gpuMemoryMb,
            @Nullable @Min(1) Long maxPricePerHour) {}

    /** What they wait for. */
    record GpuWait(int gpuMemoryMb, @Nullable Long maxPricePerHour, String currency, Instant askedAt) {}

    /** @param waitingFor null when they wait for nothing */
    record GpuWaitResponse(@Nullable GpuWait waitingFor) {}

    @NeedsKeyScope(KeyScope.SESSION_READ)
    @GetMapping
    GpuWaitResponse get(@AuthenticationPrincipal CurrentUser user) {
        return new GpuWaitResponse(waits.of(user.id())
                .map(wait -> new GpuWait(
                        wait.gpuMemoryMb(),
                        wait.maxPrice() == null
                                ? null
                                : wait.maxPrice().perHour().minorUnits(),
                        wait.currency(),
                        wait.askedAt()))
                .orElse(null));
    }

    /** Waits for this instead of anything waited for before; asking again for the same changes nothing but the date. */
    @NeedsKeyScope(KeyScope.SESSION_WRITE)
    @PutMapping
    GpuWaitResponse put(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody GpuWaitRequest request) {
        waits.ask(user.id(), request.gpuMemoryMb(), request.maxPricePerHour());
        return get(user);
    }

    @NeedsKeyScope(KeyScope.SESSION_WRITE)
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentUser user) {
        waits.forget(user.id());
    }
}
