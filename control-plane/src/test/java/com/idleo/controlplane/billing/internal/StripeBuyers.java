package com.idleo.controlplane.billing.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.TestRazorpayConfiguration;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.stripe.FakeStripe;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Renters in the US buying credit through the fake Stripe, while a test has the US open. */
final class StripeBuyers {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeStripe STRIPE = TestRazorpayConfiguration.STRIPE;

    private StripeBuyers() {}

    static void open(JdbcTemplate jdbc) {
        jdbc.update("update markets.markets set renting = true, legal_texts = 'in', payment_provider = 'stripe',"
                + " tax_rules = 'stripe-tax' where country = 'US'");
    }

    static void close(JdbcTemplate jdbc) {
        jdbc.update("update markets.markets set renting = false, legal_texts = 'none', payment_provider = 'none',"
                + " tax_rules = 'none' where country = 'US'");
    }

    static TestUser american(MockMvc mvc, JdbcTemplate jdbc) throws Exception {
        var renter = TestUsers.signUp(mvc);
        jdbc.update("update identity.users set created_at = created_at - interval '30 days' where id = ?", renter.id());
        mvc.perform(put("/v1/me/region")
                        .header("Authorization", renter.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"US\",\"timeZone\":\"America/New_York\"}"))
                .andExpect(status().isOk());
        return renter;
    }

    /** $10.00 of credit, ordered. */
    static JsonNode order(MockMvc mvc, TestUser renter) throws Exception {
        return JSON.readTree(mvc.perform(post("/v1/wallet/topups")
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":1000}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    static void send(MockMvc mvc, String type, ObjectNode object) throws Exception {
        var body = STRIPE.event(type, object);
        mvc.perform(post("/v1/payments/stripe/webhook")
                        .header("Stripe-Signature", STRIPE.signature(body, FakeStripe.WEBHOOK_SECRET, 0))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    /** Pays the order with $0.80 of tax, and Stripe says so; returns the payment's id. */
    static String paid(MockMvc mvc, JsonNode topUp) throws Exception {
        var session = topUp.get("orderId").asString();
        var payment = STRIPE.pay(session, 80);
        send(mvc, "checkout.session.completed", STRIPE.sessionObject(session));
        return payment;
    }
}
