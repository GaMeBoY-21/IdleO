package com.idleo.controlplane.scheduling.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.TestHosts;
import com.idleo.controlplane.TestHosts.ConnectedHost;
import com.idleo.controlplane.TestRates;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.sessions.GpuNeeds;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A renter's own image is offered only to a host whose GPU's driver runs the CUDA version it needs (ADR 0042), by the one
 * rule in api/cuda-drivers.json: the scheduler's filters (CandidateFinder) that matching, quotes and the server's price
 * ceiling all use.
 */
@ControlPlaneTest
class CudaMatchingTests {

    private static final java.util.UUID ANYONE = java.util.UUID.randomUUID();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    CandidateFinder finder;

    @LocalGrpcServerPort
    int grpcPort;

    private final List<ConnectedHost> hosts = new ArrayList<>();

    @AfterEach
    void disconnect() {
        hosts.forEach(ConnectedHost::disconnect);
        hosts.clear();
    }

    /** An app from before secrets would start the job without them (ADR 0088): it's offered every other job, never that one. */
    @Test
    void aJobWithSecretsIsNeverOfferedToAnAppThatCantGiveThem() throws Exception {
        var older = TestHosts.ready(mvc, grpcPort, jdbc, 2);
        var newer = TestHosts.ready(mvc, grpcPort, jdbc, 2);
        hosts.add(older);
        hosts.add(newer);
        for (var host : List.of(older, newer)) {
            jdbc.update(
                    "insert into hosts.machines (host_id, takes_secrets, reported_at) values (?, ?, now())"
                            + " on conflict (host_id) do update set takes_secrets = excluded.takes_secrets",
                    host.id(),
                    host == newer);
        }

        assertThat(free(new GpuNeeds(1024, 0, 0, null, true, false), older, newer))
                .containsExactly(newer.id());
        assertThat(free(new GpuNeeds(1024, 0, 0, null), older, newer))
                .containsExactlyInAnyOrder(older.id(), newer.id());
    }

    private List<java.util.UUID> free(GpuNeeds needs, ConnectedHost... among) {
        var ids = java.util.Arrays.stream(among).map(ConnectedHost::id).toList();
        return finder.free(ANYONE, TestRates.inr(10), needs, TestRates.india()).stream()
                .map(SchedulableHosts.Candidate::hostId)
                .filter(ids::contains)
                .toList();
    }

    @Test
    void anImageNeedingANewerCudaThanAHostsDriverIsNeverOfferedToIt() throws Exception {
        var older = TestHosts.ready(mvc, grpcPort, jdbc, 2);
        var newer = TestHosts.ready(mvc, grpcPort, jdbc, 2);
        hosts.add(older);
        hosts.add(newer);
        // The test agents report 572.16 (CUDA 12.8); the newer host's owner has updated to an R580 driver.
        jdbc.update("update hosts.host_gpus set driver_version = '581.57' where host_id = ?", newer.id());

        var ids = List.of(older.id(), newer.id());
        var forCuda13 =
                finder.free(ANYONE, TestRates.inr(10), new GpuNeeds(1024, 0, 0, "13.0"), TestRates.india()).stream()
                        .map(SchedulableHosts.Candidate::hostId)
                        .filter(ids::contains)
                        .toList();
        assertThat(forCuda13).containsExactly(newer.id());
        var forCuda12 =
                finder.free(ANYONE, TestRates.inr(10), new GpuNeeds(1024, 0, 0, "12.4"), TestRates.india()).stream()
                        .map(SchedulableHosts.Candidate::hostId)
                        .filter(ids::contains)
                        .toList();
        assertThat(forCuda12).containsExactlyInAnyOrderElementsOf(ids);
        var forNone = finder.free(ANYONE, TestRates.inr(10), new GpuNeeds(1024, 0, 0, null), TestRates.india()).stream()
                .map(SchedulableHosts.Candidate::hostId)
                .filter(ids::contains)
                .toList();
        assertThat(forNone).as("an image that names no CUDA runs anywhere").containsExactlyInAnyOrderElementsOf(ids);
        var forCuda14 =
                finder.free(ANYONE, TestRates.inr(10), new GpuNeeds(1024, 0, 0, "14.0"), TestRates.india()).stream()
                        .map(SchedulableHosts.Candidate::hostId)
                        .filter(ids::contains)
                        .toList();
        assertThat(forCuda14).as("a CUDA the table doesn't know runs nowhere").isEmpty();
    }
}
