package com.idleo.controlplane.hosts;

/** An admin marked a version of the Windows app, or took its mark off (ADR 0094). */
public record AgentVersionsChanged(String version) {}
