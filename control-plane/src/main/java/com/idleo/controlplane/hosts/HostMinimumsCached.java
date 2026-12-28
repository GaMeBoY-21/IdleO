package com.idleo.controlplane.hosts;

/**
 * Newer minimums for Windows and the NVIDIA driver were verified and cached by this instance (ADR 0092); the agent gateway
 * sends them to the agents whose streams this instance holds. Published locally, never stored, like {@link BlocklistCached}.
 */
public record HostMinimumsCached(String version) {}
