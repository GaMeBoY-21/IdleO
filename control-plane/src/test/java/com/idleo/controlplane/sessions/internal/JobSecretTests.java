package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.SecretScan;
import com.idleo.controlplane.TestTime;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.billing.internal.TestCredit;
import com.idleo.controlplane.sessions.CreateSessionRequest.SecretUse;
import gpu.agent.v1.AgentGateway.OpenStreamResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * A renter's secrets (ADR 0088): saved after a fresh sign-in and never shown again; named by a booking; in the StartSession
 * as it's delivered and in no table, log or answer; only for a laptop whose app gives them; and a token pasted where it would
 * be kept is stopped before anything is booked.
 */
@ControlPlaneTest
@ExtendWith(OutputCaptureExtension.class)
class JobSecretTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @LocalGrpcServerPort
    int grpcPort;

    private TestBookings bookings;
    private TestUser renter;
    private String value;

    @BeforeEach
    void renter() throws Exception {
        bookings = new TestBookings(mvc, context, jdbc, grpcPort);
        renter = TestUsers.signUpLasting(mvc, Duration.ofHours(2));
        TestCredit.grant(context, renter.id(), 50_000);
        value = "made-up-" + UUID.randomUUID();
    }

    @AfterEach
    void disconnect() {
        bookings.close();
    }

    private static MockHttpServletRequestBuilder save(String bearer, String name, String value) {
        return put("/v1/secrets/" + name)
                .header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("value", value)));
    }

    private MockHttpServletRequestBuilder booking(String extra) {
        return post("/v1/sessions")
                .header("Authorization", renter.bearer())
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"templateId\": \"cuda-smoke-test\", \"maxPricePaisePerMin\": 5, \"maxSpendPaise\": 10000"
                        + extra + "}");
    }

    private void takesSecrets(UUID hostId, boolean takes) {
        jdbc.update(
                "insert into hosts.machines (host_id, takes_secrets, reported_at) values (?, ?, now())"
                        + " on conflict (host_id) do update set takes_secrets = excluded.takes_secrets",
                hostId,
                takes);
    }

    @Test
    void aSecretReachesItsJobAsItStartsAndIsInNoTableLogOrAnswer(CapturedOutput output) throws Exception {
        mvc.perform(save(renter.bearer(), "HF_TOKEN", value))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("HF_TOKEN"))
                .andExpect(jsonPath("$.value").doesNotExist());
        mvc.perform(save(renter.bearer(), "OTHER", value + "-other")).andExpect(status().isOk());
        var host = bookings.host();
        takesSecrets(host.id(), true);
        var booked = mvc.perform(booking(", \"secrets\": [{\"name\": \"HF_TOKEN\", \"variable\": true}]"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.secrets[0].name").value("HF_TOKEN"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        var sessionId = UUID.fromString(JSON.readTree(booked).get("id").asString());

        // Not deleted while the session could still move to another laptop and need it again.
        mvc.perform(delete("/v1/secrets/HF_TOKEN").header("Authorization", renter.bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/secret-in-use"));

        host.reply(bookings.offerFor(host, sessionId), true, TestBookings.ACCEPT);
        var start = host.awaitStart(TestBookings.WAIT).getStartSession();
        assertThat(start.getSecretCount()).isEqualTo(1);
        assertThat(start.getCredentials().getSecretsList()).singleElement().satisfies(secret -> {
            assertThat(secret.getName()).isEqualTo("HF_TOKEN");
            assertThat(secret.getValue()).isEqualTo(value);
            assertThat(secret.getVariable()).isTrue();
        });

        assertThat(SecretScan.tablesContaining(jdbc, value)).isEmpty();
        assertThat(output.getAll()).doesNotContain(value);
        var queued = OpenStreamResponse.parseFrom(jdbc.queryForObject(
                "select payload from agentgateway.agent_commands where session_id = ? and type = 'start_session'",
                byte[].class,
                sessionId));
        assertThat(queued.getStartSession().hasCredentials()).isFalse();
        for (var path : new String[] {"/v1/secrets", "/v1/sessions/" + sessionId, "/v1/sessions"}) {
            assertThat(mvc.perform(get(path).header("Authorization", renter.bearer()))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString())
                    .contains("HF_TOKEN")
                    .doesNotContain(value);
        }
        // The export has its name and never its value.
        assertThat(JSON.writeValueAsString(
                        context.getBean(SessionsPersonalData.class).export(renter.id())))
                .contains("HF_TOKEN")
                .doesNotContain(value);
    }

    @Test
    void aSealedValueOpensOnlyInItsOwnRow() throws Exception {
        var other = TestUsers.signUp(mvc);
        mvc.perform(save(renter.bearer(), "HF_TOKEN", value)).andExpect(status().isOk());
        mvc.perform(save(other.bearer(), "HF_TOKEN", "another-" + value)).andExpect(status().isOk());
        jdbc.update(
                "update sessions.secrets set sealed = (select sealed from sessions.secrets where user_id = ?)"
                        + " where user_id = ?",
                renter.id(),
                other.id());
        var secrets = context.getBean(JobSecrets.class);
        var use = List.of(new SecretUse("HF_TOKEN", false));
        assertThat(secrets.forJob(renter.id(), use).getFirst().value()).isEqualTo(value);
        assertThatThrownBy(() -> secrets.forJob(other.id(), use)).hasMessageNotContaining(value);
    }

    @Test
    void savingOneNeedsAFreshSignInAndAKeyNeverCan() throws Exception {
        var subject = jdbc.queryForObject(
                "select subject from identity.external_identities where user_id = ?", String.class, renter.id());
        var email = jdbc.queryForObject("select email from identity.users where id = ?", String.class, renter.id());
        var stale = TestUsers.bearer(subject, email, TestTime.now().minus(Duration.ofMinutes(20)), Duration.ofHours(2));
        mvc.perform(save(stale, "HF_TOKEN", value))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/fresh-sign-in-required"));
        var key = JSON.readTree(mvc.perform(post("/v1/api-keys")
                                .header("Authorization", renter.bearer())
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"ci\",\"scope\":\"full\"}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("key")
                .asString();
        mvc.perform(save("Bearer " + key, "HF_TOKEN", value))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/browser-sign-in-required"));
    }

    @Test
    void whatCantBeASecretIsRefusedWithoutRepeatingIt() throws Exception {
        for (var name : new String[] {"hf_token", "PATH", "LD_PRELOAD", "PYTHONSTARTUP", "SESSION_PARAM_X", "1A"}) {
            mvc.perform(save(renter.bearer(), name, value)).andExpect(status().isBadRequest());
        }
        for (var bad : new String[] {"aB3-xy", "        ", "x".repeat(8193), "nul-" + '\0' + "-inside"}) {
            var answer = mvc.perform(save(renter.bearer(), "HF_TOKEN", bad))
                    .andExpect(status().isBadRequest())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            assertThat(answer).doesNotContain(bad.isBlank() ? "\u0000" : bad);
        }
        // Someone else's, or a value pasted where the name goes: refused, and not said back.
        mvc.perform(save(TestUsers.signUp(mvc).bearer(), "THEIRS", value)).andExpect(status().isOk());
        for (var name : new String[] {"THEIRS", value}) {
            assertThat(mvc.perform(booking(", \"secrets\": [{\"name\": \"" + name + "\"}]"))
                            .andExpect(status().isBadRequest())
                            .andReturn()
                            .getResponse()
                            .getContentAsString())
                    .contains("secrets[0].name")
                    .doesNotContain(name);
        }
    }

    @Test
    void aTokenPastedIntoAParameterIsStoppedBeforeBookingAndIsKeptNowhere(CapturedOutput output) throws Exception {
        var token = "hf_" + "Ab1".repeat(12);
        for (var path : new String[] {"/v1/sessions", "/v1/session-quotes"}) {
            var answer = mvc.perform(post(path)
                            .header("Authorization", renter.bearer())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(
                                    "{\"templateId\": \"custom-image\", \"maxPricePaisePerMin\": 5, \"maxSpendPaise\": 10000,"
                                            + " \"params\": {\"command\": \"python a.py --token " + token + "\"}}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("/problems/token-in-parameter"))
                    .andExpect(jsonPath("$.errors[0].field").value("params.command"))
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            assertThat(answer).doesNotContain(token);
        }
        assertThat(SecretScan.tablesContaining(jdbc, token)).isEmpty();
        assertThat(output.getAll()).doesNotContain(token);
    }
}
