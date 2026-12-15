package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/** A person is told of a sign-in from a kind of device their account hasn't used, and of every command line (ADR 0026). */
@ControlPlaneTest
class NewDeviceTests {

    private static final String CHROME =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%s.0.0.0 Safari/537.36";
    private static final String IPHONE = "Mozilla/5.0 (iPhone; CPU iPhone OS 19_1 like Mac OS X) AppleWebKit/605.1.15"
            + " (KHTML, like Gecko) Version/19.1 Mobile/15E148 Safari/604.1";
    private static final String KIND = "new-device-sign-in";

    @Autowired
    MockMvc mvc;

    @Autowired
    MutableClock clock;

    @BeforeEach
    void fromTheClock() {
        start = clock.instant().minusSeconds(600);
    }

    @Autowired
    JdbcTemplate jdbc;

    private final JsonMapper json = JsonMapper.builder().build();
    private final String subject = UUID.randomUUID().toString();
    private Instant start;

    /** Signs in {@code minute} minutes after the first, from the browser. */
    private UUID signIn(int minute, String browser) throws Exception {
        var token = TestIssuers.get()
                .token(claims -> claims.subject(subject)
                        .claim("email", subject + "@example.com")
                        .claim("auth_time", start.plusSeconds(minute * 60L).getEpochSecond()));
        return UUID.fromString(json.readTree(mvc.perform(get("/v1/me")
                                .header("Authorization", "Bearer " + token)
                                .header("User-Agent", browser))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("id")
                .asString());
    }

    @Test
    void onlyANewKindOfDeviceIsToldNotTheFirstNorABrowsersUpdate() throws Exception {
        var user = signIn(0, CHROME.formatted("142"));
        signIn(1, CHROME.formatted("143"));
        signIn(2, IPHONE);
        signIn(3, IPHONE);
        signIn(4, CHROME.formatted("144"));

        var told = Notices.await(jdbc, user, KIND, 1);
        Thread.sleep(300);
        assertThat(Notices.of(jdbc, user, KIND)).hasSize(1);
        assertThat(told.getFirst())
                .containsEntry("title", "New sign-in to your account")
                .containsEntry("link", "/account/");
        assertThat(told.getFirst().get("body").toString()).startsWith("Safari on an iPhone signed in on ");
        assertThat(jdbc.queryForList(
                        "select distinct device_family from identity.security_events where user_id = ? and kind = 'sign_in'",
                        String.class,
                        user))
                .as("hashes, never the browser's own words")
                .hasSize(2)
                .allMatch(family -> family.matches("[0-9a-f]{64}"));
    }

    @Test
    void anApprovedCommandLineIsAlwaysTold() throws Exception {
        var user = TestUsers.signUp(mvc);
        var login = json.readTree(mvc.perform(post("/v1/cli-logins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceName\":\"asha-laptop\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
        mvc.perform(post("/v1/cli-logins/" + login.get("id").asString() + "/approve")
                        .header("Authorization", user.bearer()))
                .andExpect(status().isOk());

        var told = Notices.await(jdbc, user.id(), KIND, 1);
        assertThat(told).hasSize(1);
        assertThat(told.getFirst().get("body").toString()).startsWith("The command line on asha-laptop signed in on ");
    }
}
