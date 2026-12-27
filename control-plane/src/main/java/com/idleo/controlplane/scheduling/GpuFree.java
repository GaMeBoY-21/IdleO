package com.idleo.controlplane.scheduling;

import com.idleo.controlplane.HourlyPrice;
import java.time.Instant;
import java.util.UUID;

/**
 * A GPU like the one a renter waits for is free (ADR 0087): told once, and nothing is held for them. Durable.
 *
 * @param gpu its id in the list of GPUs
 * @param price what this renter would pay
 * @param askedAt when they asked, which tells one wish from the next
 */
public record GpuFree(UUID userId, UUID gpu, String model, int gpuMemoryMb, HourlyPrice price, Instant askedAt) {}
