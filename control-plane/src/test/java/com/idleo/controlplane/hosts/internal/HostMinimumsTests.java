package com.idleo.controlplane.hosts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.TestAgent;
import com.idleo.controlplane.TestReleaseKeys;
import com.idleo.controlplane.agentgateway.AgentPresence;
import gpu.agent.v1.Telemetry.OperatingSystem;
import gpu.agent.v1.Telemetry.OutOfDate;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The minimums for Windows and the NVIDIA driver (ADR 0092): the signed list reaches the agents that hold an older one and no
 * other, a list that doesn't verify is never sent, and a laptop that says it is out of date, or that its WSL is on mirrored
 * networking, is known to be.
 */
@ControlPlaneTest
class HostMinimumsTests {

    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String OLDER = "2026-12-28";
    private static final String NEWER = "2027-01-20";

    @Autowired
    MockMvc mvc;

    @Autowired
    AgentReleaseFeed feed;

    @Autowired
    AgentPresence presence;

    @LocalGrpcServerPort
    int grpcPort;

    private static byte[] list(String version) {
        return "{\"version\":\"%s\",\"windows\":[{\"build\":26200}],\"drivers\":[{\"branch\":\"R620\"}]}"
                .formatted(version)
                .getBytes(StandardCharsets.UTF_8);
    }

    private TestAgent.Stream connect(TestAgent agent, String held) throws Exception {
        var stream = TestAgent.open(agent.channel(grpcPort));
        var hello = TestAgent.hello(OperatingSystem.OPERATING_SYSTEM_WINDOWS, "0.1.0", TestAgent.GPU_A);
        stream.send(hello.toBuilder()
                .setHello(hello.getHello().toBuilder().setHostMinimumsVersion(held))
                .build());
        assertThat(stream.next(WAIT).hasWelcome()).isTrue();
        return stream;
    }

    @Test
    void onlyAVerifiedListReachesAnAgentAndOnlyOneThatHoldsAnOlderOne() throws Exception {
        var older = connect(TestAgent.enrol(mvc, grpcPort), OLDER);
        var none = connect(TestAgent.enrol(mvc, grpcPort), "");
        var current = connect(TestAgent.enrol(mvc, grpcPort), NEWER);
        try {
            var forged = list("2028-01-01");
            feed.acceptMinimums(forged, TestReleaseKeys.sign(TestReleaseKeys.another(), forged));
            var blocklist = TestBlocklists.list("2028-01-01");
            feed.acceptMinimums(blocklist, TestReleaseKeys.get().sign(blocklist));
            assertThat(feed.newerMinimums(OLDER)).isEmpty();

            var file = list(NEWER);
            feed.acceptMinimums(file, TestReleaseKeys.get().sign(file));

            var sent = older.await(message -> message.hasUpdateHostMinimums(), WAIT)
                    .getUpdateHostMinimums();
            assertThat(sent.getVersion()).isEqualTo(NEWER);
            assertThat(sent.getMinimums().toByteArray()).isEqualTo(file);
            assertThat(sent.getSignature().toByteArray())
                    .isEqualTo(TestReleaseKeys.get().sign(file));
            for (var stream : List.of(none, current)) {
                assertThat(stream.receives(message -> message.hasUpdateHostMinimums(), Duration.ofMillis(500)))
                        .isFalse();
            }
        } finally {
            older.close();
            none.close();
            current.close();
        }
    }

    @Test
    void aLaptopOnMirroredNetworkingIsKnownToBeAndItsOwnerIsTold() throws Exception {
        var agent = TestAgent.enrol(mvc, grpcPort);
        var stream = connect(agent, OLDER);
        try {
            for (var mirrored : List.of(true, false)) {
                var heartbeat = TestAgent.heartbeat(TestAgent.GPU_A, 50, 0);
                stream.send(heartbeat.toBuilder()
                        .setHeartbeat(heartbeat.getHeartbeat().toBuilder().setMirroredNetwork(mirrored))
                        .build());
                Awaitility.await().atMost(WAIT).untilAsserted(() -> {
                    var live = presence.live(List.of(agent.hostId)).get(agent.hostId);
                    assertThat(live.mirroredNetwork()).isEqualTo(mirrored);
                    assertThat(live.outOfDate()).isFalse();
                    mvc.perform(get("/v1/hosts/" + agent.hostId).header("Authorization", agent.bearer))
                            .andExpect(jsonPath("$.mirroredNetwork").value(mirrored));
                });
            }
        } finally {
            stream.close();
        }
    }

    @Test
    void aLaptopThatSaysItIsOutOfDateIsKnownToBeUntilItSaysOtherwise() throws Exception {
        var agent = TestAgent.enrol(mvc, grpcPort);
        var stream = connect(agent, OLDER);
        try {
            for (var says : List.of(OutOfDate.OUT_OF_DATE_WINDOWS, OutOfDate.OUT_OF_DATE_UNSPECIFIED)) {
                var heartbeat = TestAgent.heartbeat(TestAgent.GPU_A, 50, 0);
                stream.send(heartbeat.toBuilder()
                        .setHeartbeat(heartbeat.getHeartbeat().toBuilder().setOutOfDate(says))
                        .build());
                Awaitility.await()
                        .atMost(WAIT)
                        .untilAsserted(() -> assertThat(presence.live(List.of(agent.hostId))
                                        .get(agent.hostId)
                                        .outOfDate())
                                .isEqualTo(says != OutOfDate.OUT_OF_DATE_UNSPECIFIED));
            }
        } finally {
            stream.close();
        }
    }
}
