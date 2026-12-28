package com.idleo.controlplane.hosts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Notices;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestHosts;
import gpu.agent.v1.AgentGateway.OpenStreamResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * Blocking a version of the app (ADR 0094): another admin approves it, the audit log keeps the reason, a laptop on it
 * gets no jobs and is told why, and one that goes back to it (an update rolled back) is told the same.
 */
@ControlPlaneTest
class AgentVersionsTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration WAIT = Duration.ofSeconds(5);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    StringRedisTemplate redis;

    @LocalGrpcServerPort
    int grpcPort;

    private boolean takesNoJobs(UUID hostId) {
        return "true".equals(redis.opsForHash().get("agentgateway:presence:" + hostId, "update_required"));
    }

    private void awaitTakesNoJobs(UUID hostId, boolean expected) throws InterruptedException {
        var deadline = System.nanoTime() + WAIT.toNanos();
        while (takesNoJobs(hostId) != expected && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(takesNoJobs(hostId)).isEqualTo(expected);
    }

    private static boolean notice(OpenStreamResponse message, String words) {
        return message.hasHostStatus()
                && message.getHostStatus().getUpdateNotice().equals(words);
    }

    @Test
    void aBlockedVersionGetsNoJobsItsHostIsToldWhyAndGoingBackToItChangesNothing() throws Exception {
        var release = "7.7.1";
        var words = "This version loses jobs when the laptop sleeps.";
        var host = TestHosts.connectAs(mvc, grpcPort, release);
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        TestAdmins.signIn(mvc, jdbc, clock);
        try {
            awaitTakesNoJobs(host.id(), false);

            var asked = mvc.perform(admin.as(post("/admin/v1/agent-versions/" + release + "/mark"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"mark\":\"blocked\",\"hostMessage\":\"" + words
                                    + "\",\"reason\":\"sessions are lost on sleep\"}"))
                    .andReturn()
                    .getResponse();
            assertThat(asked.getStatus()).as(asked.getContentAsString()).isEqualTo(202);
            assertThat(takesNoJobs(host.id())).as("nothing until approved").isFalse();

            TestAdmins.approve(mvc, jdbc, clock, asked.getContentAsString());

            host.stream().await(message -> notice(message, words), WAIT);
            awaitTakesNoJobs(host.id(), true);
            assertThat(jdbc.queryForObject(
                            "select reason from identity.audit_log where action = 'version.mark' and target_id = ?",
                            String.class,
                            release))
                    .isEqualTo("sessions are lost on sleep");
            var owner =
                    jdbc.queryForObject("select owner_user_id from hosts.hosts where id = ?", UUID.class, host.id());
            assertThat(Notices.await(jdbc, owner, "agent-update-needed", 1)).hasSize(1);
            var listed = JSON.readTree(mvc.perform(admin.as(get("/admin/v1/agent-versions")))
                    .andReturn()
                    .getResponse()
                    .getContentAsString());
            var row = listed.get("items")
                    .valueStream()
                    .filter(item -> item.get("id").asString().equals(release))
                    .findFirst()
                    .orElseThrow();
            assertThat(row.get("state").asString()).isEqualTo("blocked");
            assertThat(row.get("laptops").asLong()).isEqualTo(1);

            // An update it couldn't run is rolled back to the blocked version: still no jobs, the same words.
            host = TestHosts.reconnect(host, grpcPort, release);
            host.stream().await(message -> notice(message, words), WAIT);
            awaitTakesNoJobs(host.id(), true);
        } finally {
            jdbc.update("update hosts.agent_versions set mark = 'none' where release = ?", release);
            host.disconnect();
        }
    }
}
