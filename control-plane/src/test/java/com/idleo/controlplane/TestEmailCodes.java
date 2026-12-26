package com.idleo.controlplane;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.notifications.internal.RecordingEmailSender;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/** Sign-in codes by email, asked for and typed as the app does (ADR 0084). */
final class TestEmailCodes {

    private static final Pattern CODE = Pattern.compile("^(\\d{6}) ");

    record Sent(UUID id, String code, String subject, String text, String html) {}

    private final MockMvc mvc;
    private final RecordingEmailSender emails;

    TestEmailCodes(MockMvc mvc, RecordingEmailSender emails) {
        this.mvc = mvc;
        this.emails = emails;
    }

    ResultActions post(String email, String device, String address) throws Exception {
        return mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/v1/public/email-codes")
                        .with(request -> {
                            request.setRemoteAddr(address);
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"device\":\"" + device + "\"}"));
    }

    /** Asks from a device and an address nobody else has, so no other test's asks count. */
    Sent ask(String email) throws Exception {
        var random = ThreadLocalRandom.current();
        return ask(
                email,
                "device-" + UUID.randomUUID(),
                "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(1, 255));
    }

    Sent ask(String email, String device, String address) throws Exception {
        var answer = post(email, device, address)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        var sent = emails.sent().stream()
                .filter(one -> one.to().equals(email))
                .reduce((older, newer) -> newer)
                .orElseThrow();
        var code = CODE.matcher(sent.subject());
        if (!code.find()) {
            throw new AssertionError("no code in the subject");
        }
        var id = UUID.fromString(
                JsonMapper.builder().build().readTree(answer).get("id").asString());
        return new Sent(id, code.group(1), sent.subject(), sent.text(), sent.html());
    }

    ResultActions confirm(UUID id, String code) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/v1/public/email-codes/" + id + "/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"));
    }

    /** The person opens the email and types its code: what signing in by code does before the provider's part. */
    void open(String email) throws Exception {
        var sent = ask(email);
        confirm(sent.id(), sent.code()).andExpect(status().isOk());
    }
}
