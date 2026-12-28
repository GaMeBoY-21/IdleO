package com.idleo.controlplane.sessions.internal;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/**
 * One trace for each rental, from the press to its job running (ADR 0036), drawn once it runs from the times its own rows
 * keep: the booking, a GPU accepting it, the start reaching the laptop, and the job running. Every rental is traced,
 * whatever share of requests is: rentals are few, and the one asked about is never the one in ten.
 */
@Component
class RentalTrace {

    private static final String NAME = "rental";

    private final Tracer tracer;

    RentalTrace(OpenTelemetry openTelemetry) {
        this.tracer = openTelemetry.getTracer("com.idleo.sessions");
    }

    void record(UUID sessionId, Instant booked, Instant accepted, @Nullable Instant sent, Instant running) {
        var rental = tracer.spanBuilder(NAME)
                .setNoParent()
                .setStartTimestamp(booked)
                .setAttribute("session.id", sessionId.toString())
                .startSpan();
        var within = Context.root().with(rental);
        var delivered = sent == null ? accepted : sent;
        stage(within, "find a GPU", booked, accepted);
        stage(within, "send the start", accepted, delivered);
        stage(within, "start the job", delivered, running);
        rental.end(running);
    }

    private void stage(Context within, String name, Instant from, Instant to) {
        tracer.spanBuilder(name)
                .setParent(within)
                .setStartTimestamp(from)
                .startSpan()
                .end(to);
    }

    /** Spring Boot's own sampler (a share of traces, by {@code management.tracing.sampling.probability}), but every rental. */
    @Bean
    static Sampler everyRentalElseAShare(@Value("${management.tracing.sampling.probability:0.1}") double probability) {
        var share = Sampler.parentBased(Sampler.traceIdRatioBased(probability));
        return new Sampler() {
            @Override
            public SamplingResult shouldSample(
                    Context parent,
                    String traceId,
                    String name,
                    SpanKind kind,
                    Attributes attributes,
                    List<LinkData> links) {
                return NAME.equals(name)
                        ? SamplingResult.recordAndSample()
                        : share.shouldSample(parent, traceId, name, kind, attributes, links);
            }

            @Override
            public String getDescription() {
                return "every rental, else " + share.getDescription();
            }
        };
    }
}
