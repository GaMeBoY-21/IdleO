package com.idleo.controlplane.scheduling.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.TestHosts;
import com.idleo.controlplane.TestHosts.ConnectedHost;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.billing.internal.TestCredit;
import com.idleo.controlplane.billing.internal.TestExchangeRates;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A renter in the US booking a laptop in India (ADR 0066), through the API: the quote, the rate it locks and the hold. */
@ControlPlaneTest
class BookingAcrossCurrenciesTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @LocalGrpcServerPort
    int grpcPort;

    private ConnectedHost host;

    @BeforeEach
    void openTheUs() {
        TestExchangeRates.keep(context);
        jdbc.update("update markets.markets set renting = true, legal_texts = 'in' where country = 'US'");
    }

    @AfterEach
    void tidy() {
        jdbc.update("update markets.markets set renting = false, legal_texts = 'none' where country = 'US'");
        if (host != null) {
            host.disconnect();
        }
    }

    private TestUser american() throws Exception {
        var renter = TestUsers.signUp(mvc);
        mvc.perform(put("/v1/me/region")
                        .header("Authorization", renter.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"US\",\"timeZone\":\"America/New_York\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.region.currency").value("USD"))
                .andExpect(jsonPath("$.region.timeZone").value("America/New_York"));
        return renter;
    }

    private MockHttpServletResponse send(String path, TestUser renter, String more) throws Exception {
        return mvc.perform(post(path)
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateId\":\"cuda-smoke-test\",\"maxSpendPaise\":500" + more + "}"))
                .andReturn()
                .getResponse();
    }

    private static JsonNode json(MockHttpServletResponse response) throws Exception {
        return JSON.readTree(response.getContentAsString());
    }

    @Test
    void theQuoteTheHoldAndTheSessionShowBothCurrencies() throws Exception {
        host = TestHosts.ready(mvc, grpcPort, jdbc, 33);
        var renter = american();
        TestCredit.grant(context, renter.id(), 1_000);

        var answer = send("/v1/session-quotes", renter, ",\"maxPricePerHour\":24");
        assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(200);
        var quote = json(answer);
        assertThat(quote.get("currency").asString()).isEqualTo("USD");
        assertThat(quote.get("pricePerHour").get("max").asLong()).isEqualTo(24);
        assertThat(quote.get("holdPaise").asLong()).as("half an hour at $0.24").isEqualTo(12);
        var conversion = quote.get("conversion");
        assertThat(conversion.get("marginPercent").asDouble()).isEqualTo(2.0);
        assertThat(conversion.get("hostPrices").get(0).get("currency").asString())
                .isEqualTo("INR");

        var stale = send("/v1/sessions", renter, ",\"maxPricePerHour\":24,\"fxQuoteId\":\"" + UUID.randomUUID() + "\"");
        assertThat(stale.getStatus()).isEqualTo(409);
        assertThat(json(stale).get("type").asString()).isEqualTo("/problems/rates-changed");

        var booked = send(
                "/v1/sessions",
                renter,
                ",\"maxPricePerHour\":24,\"fxQuoteId\":\""
                        + conversion.get("fxQuoteId").asString() + "\"");
        assertThat(booked.getStatus()).as(booked.getContentAsString()).isEqualTo(201);
        var id = json(booked).get("id").asString();
        var session = matched(renter, id);
        assertThat(session.get("currency").asString()).isEqualTo("USD");
        assertThat(session.get("pricePerHour").asLong()).isEqualTo(24);
        assertThat(session.get("reservedPaise").asLong()).isEqualTo(12);
        assertThat(session.get("conversion").get("hostPricePerHour").asLong()).isEqualTo(1_980);
        assertThat(session.get("conversion").get("hostCurrency").asString()).isEqualTo("INR");
        assertThat(jdbc.queryForObject(
                        "select currency || ' ' || amount_paise from billing.reservations where session_id = ?::uuid",
                        String.class,
                        id))
                .isEqualTo("USD 12");
        mvc.perform(post("/v1/sessions/" + id + "/cancel").header("Authorization", renter.bearer()));
    }

    private JsonNode matched(TestUser renter, String id) throws Exception {
        for (int tried = 0; ; tried++) {
            var session = json(mvc.perform(get("/v1/sessions/" + id).header("Authorization", renter.bearer()))
                    .andReturn()
                    .getResponse());
            if (session.get("pricePerHour").isNumber()) {
                return session;
            }
            assertThat(tried).as("never matched: " + session).isLessThan(100);
            Thread.sleep(100);
        }
    }

    @Test
    void onlyHostsWhereTheRenterChoseAreOffered() throws Exception {
        host = TestHosts.ready(mvc, grpcPort, jdbc, 33);
        var renter = american();
        TestCredit.grant(context, renter.id(), 1_000);

        assertThat(json(send("/v1/session-quotes", renter, ",\"maxPricePerHour\":24"))
                        .get("hostsFitNow")
                        .asInt())
                .isPositive();
        assertThat(json(send("/v1/session-quotes", renter, ",\"maxPricePerHour\":24,\"hostsIn\":\"my-country\""))
                        .get("hostsFitNow")
                        .asInt())
                .as("the only laptops are in India")
                .isZero();
        assertThat(json(send("/v1/session-quotes", renter, ",\"maxPricePerHour\":24,\"hostsIn\":\"eu\""))
                        .get("hostsFitNow")
                        .asInt())
                .isZero();
    }

    @Test
    void moneyFixesTheAccountsCurrency() throws Exception {
        var renter = american();
        TestCredit.grant(context, renter.id(), 1_000);

        mvc.perform(put("/v1/me/region")
                        .header("Authorization", renter.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"IN\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/country-change-refused"));
    }
}
