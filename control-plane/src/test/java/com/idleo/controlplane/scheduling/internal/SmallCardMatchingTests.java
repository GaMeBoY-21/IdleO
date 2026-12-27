package com.idleo.controlplane.scheduling.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.TestHosts;
import com.idleo.controlplane.TestHosts.ConnectedHost;
import com.idleo.controlplane.TestRates;
import com.idleo.controlplane.sessions.GpuNeeds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** A renter never gets a card their job can't run on (ADR 0085), by the scheduler's own filters (CandidateFinder). */
@ControlPlaneTest
class SmallCardMatchingTests {

    private static final java.util.UUID ANYONE = java.util.UUID.randomUUID();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    CandidateFinder finder;

    @LocalGrpcServerPort
    int grpcPort;

    private ConnectedHost host;

    @AfterEach
    void disconnect() {
        host.disconnect();
    }

    @Test
    void aCardOf4094MbIsOfferedA4GbJobAndNeverAnEightGbOneAndNoneOnceItsTooOld() throws Exception {
        host = TestHosts.ready(mvc, grpcPort, jdbc, 2);
        jdbc.update(
                "update hosts.host_gpus set model = 'NVIDIA GeForce GTX 1650', vram_mb = 4094, compute_capability = '7.5'"
                        + " where host_id = ?",
                host.id());

        assertThat(offered(4_000)).isTrue();
        assertThat(offered(6_000)).isFalse();
        assertThat(offered(8_000)).isFalse();

        // The same memory on a card older than Turing, or one that doesn't say: never offered anything.
        for (var refused : new String[] {"6.1", "", "new"}) {
            jdbc.update("update hosts.host_gpus set compute_capability = ? where host_id = ?", refused, host.id());
            assertThat(offered(1_024)).as("compute capability '%s'", refused).isFalse();
        }
    }

    private boolean offered(int vramMb) {
        return finder.free(ANYONE, TestRates.inr(10), new GpuNeeds(vramMb, 0, 0, null), TestRates.india()).stream()
                .anyMatch(candidate -> candidate.hostId().equals(host.id()));
    }
}
