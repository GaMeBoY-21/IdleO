package com.idleo.controlplane.scheduling.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestRates;
import com.idleo.controlplane.agentgateway.AgentPresence;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.SessionBookings;
import gpu.agent.v1.Session.SessionSpec;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** The shared view of the fleet (ADR 0065): read once for everyone, and never trusted for a "none" or an offer. */
class FleetTests {

    private static final java.util.UUID ANYONE = java.util.UUID.randomUUID();

    private final List<SchedulableHosts.Candidate> listed = new ArrayList<>();
    private final Set<UUID> busy = new HashSet<>();
    private final Set<UUID> outOfDate = new HashSet<>();
    private final Set<UUID> mirrored = new HashSet<>();
    private final Set<UUID> mustUpdate = new HashSet<>();
    private int wholeReads;

    private final CandidateFinder finder = new CandidateFinder(
            new Fleet(
                    new SchedulableHosts() {
                        @Override
                        public List<Candidate> listedForBatch() {
                            wholeReads++;
                            return List.copyOf(listed);
                        }

                        @Override
                        public List<Candidate> listedForBatch(Collection<UUID> hostIds) {
                            return listed.stream()
                                    .filter(host -> hostIds.contains(host.hostId()))
                                    .toList();
                        }

                        @Override
                        public boolean lockForBooking(UUID hostId) {
                            throw new UnsupportedOperationException();
                        }

                        @Override
                        public boolean lockForPick(UUID hostId) {
                            throw new UnsupportedOperationException();
                        }

                        @Override
                        public java.util.Optional<UUID> byListing(UUID listingId) {
                            throw new UnsupportedOperationException();
                        }
                    },
                    hostIds -> new AgentPresence.Lookup(
                            hostIds.stream().collect(Collectors.toMap(id -> id, this::idle)), true),
                    (SessionBookings) Proxy.newProxyInstance(
                            getClass().getClassLoader(),
                            new Class<?>[] {SessionBookings.class},
                            (proxy, method, args) -> {
                                assertThat(method.getName()).isEqualTo("hostsWithLiveSessions");
                                return Set.copyOf(busy);
                            }),
                    new SchedulingProperties(
                            Duration.ofSeconds(10),
                            3,
                            Duration.ofSeconds(1),
                            Duration.ofSeconds(5),
                            Duration.ofMinutes(10),
                            Duration.ofHours(1),
                            Map.of())),
            user -> Set.of());

    private AgentPresence.LiveAgent idle(UUID hostId) {
        return new AgentPresence.LiveAgent(
                hostId,
                Instant.EPOCH,
                // Its app must update or is blocked (ADR 0094), which AgentVersions says at each heartbeat.
                mustUpdate.contains(hostId),
                false,
                outOfDate.contains(hostId),
                mirrored.contains(hostId),
                List.of(),
                false,
                100_000,
                List.of(50),
                List.of(),
                List.of());
    }

    private SchedulableHosts.Candidate host(int price) {
        return host(price, null);
    }

    private SchedulableHosts.Candidate host(int price, @Nullable UUID testRenterId) {
        var host = new SchedulableHosts.Candidate(
                UUID.randomUUID(),
                TestRates.inr(price),
                "IN",
                80,
                "GPU-1",
                8192,
                "RTX 4060",
                0,
                false,
                0.5,
                0.5,
                "572.16",
                testRenterId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                SchedulableHosts.Facts.NONE);
        listed.add(host);
        return host;
    }

    private static Scoring.Candidate candidate(SchedulableHosts.Candidate host) {
        return new Scoring.Candidate(host.hostId(), host.price(), host.price(), host.gpuUuid());
    }

    private static SessionBookings.BookingRequest booking(int maxPrice) {
        return new SessionBookings.BookingRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "REQUESTED",
                1,
                1,
                SessionSpec.getDefaultInstance(),
                8000,
                0,
                TestRates.inr(maxPrice),
                Paise.of(2000),
                TestRates.india(),
                null,
                false);
    }

    @Test
    void theFleetIsReadOnceForEveryoneWhoAsks() {
        host(10);
        for (int asked = 0; asked < 50; asked++) {
            assertThat(finder.look()).hasSize(1);
            assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                    .hasSize(1);
        }
        assertThat(wholeReads).isEqualTo(1);
    }

    @Test
    void noneIsOnlySaidOfTheFleetAsItIsNow() {
        assertThat(finder.look()).isEmpty();
        var arrived = host(10);

        assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                .containsExactly(arrived);
    }

    @Test
    void aHostThisInstanceMatchedIsFreeForNobodyElse() {
        var first = host(10);
        var second = host(10);
        assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                .containsExactly(first, second);

        finder.matched(first.hostId());

        assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                .containsExactly(second);
    }

    @Test
    void aHostBookedOrDearerSinceIsNotOffered() {
        var booked = host(10);
        var dearer = host(10);
        var still = host(10);
        assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                .hasSize(3);

        busy.add(booked.hostId());
        listed.remove(dearer);
        listed.add(new SchedulableHosts.Candidate(
                dearer.hostId(),
                TestRates.inr(21),
                "IN",
                80,
                "GPU-1",
                8192,
                "RTX 4060",
                0,
                false,
                0.5,
                0.5,
                "572.16",
                null,
                dearer.ownerId(),
                dearer.listingId(),
                SchedulableHosts.Facts.NONE));

        assertThat(finder.stillFree(booking(20), List.of(candidate(booked), candidate(dearer), candidate(still))))
                .containsExactly(candidate(still));
    }

    @Test
    void aLaptopMissingSecurityFixesOrOnMirroredNetworkingIsOnlineAndGetsNoJob() {
        var current = host(10);
        var old = host(10);
        outOfDate.add(old.hostId());
        var changed = host(10);
        mirrored.add(changed.hostId());

        assertThat(finder.look())
                .allMatch(CandidateFinder.Looked::online)
                .filteredOn(CandidateFinder.Looked::free)
                .extracting(CandidateFinder.Looked::candidate)
                .containsExactly(current);
        assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                .containsExactly(current);
        assertThat(finder.stillFree(booking(20), List.of(candidate(old), candidate(changed))))
                .isEmpty();
    }

    @Test
    void aLaptopWhoseAppMustUpdateOrIsBlockedGetsNoJob() {
        var current = host(10);
        var held = host(10);
        mustUpdate.add(held.hostId());

        assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                .containsExactly(current);
        assertThat(finder.stillFree(booking(20), List.of(candidate(held)))).isEmpty();
    }

    @Test
    void ourTestMachineIsOfferedOnlyToItsOwnAccount() {
        var real = host(10);
        var booking = booking(20);
        var ours = host(10, booking.renterId());

        assertThat(finder.look()).extracting(CandidateFinder.Looked::candidate).containsExactly(real);
        assertThat(finder.free(ANYONE, TestRates.inr(20), new GpuNeeds(8000, 0, 0, null), TestRates.india()))
                .containsExactly(real);
        assertThat(finder.stillFree(booking(20), List.of(candidate(real), candidate(ours))))
                .containsExactly(candidate(real));
        assertThat(finder.stillFree(booking, List.of(candidate(real), candidate(ours))))
                .containsExactly(candidate(real), candidate(ours));
    }
}
