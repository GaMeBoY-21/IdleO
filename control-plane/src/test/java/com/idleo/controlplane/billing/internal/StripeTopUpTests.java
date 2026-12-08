package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.StripeApi;
import com.idleo.controlplane.TestRazorpayConfiguration;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.billing.TaxExport;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.stripe.FakeStripe;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Credit bought through Stripe (ADR 0066), by a renter in the US: the tax Stripe adds is owed and never credit, a signed
 * event credits once, and a refund and a chargeback take the tax back with the credit.
 */
@ControlPlaneTest
class StripeTopUpTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeStripe STRIPE = TestRazorpayConfiguration.STRIPE;

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    CreditRefunds refunds;

    @Autowired
    StripePayments stripe;

    @BeforeEach
    void openTheUs() {
        TestExchangeRates.keep(context);
        STRIPE.clock = clock;
        jdbc.update("update markets.markets set renting = true, legal_texts = 'in', payment_provider = 'stripe',"
                + " tax_rules = 'stripe-tax' where country = 'US'");
    }

    @AfterEach
    void closeTheUs() {
        jdbc.update("update markets.markets set renting = false, legal_texts = 'none', payment_provider = 'none',"
                + " tax_rules = 'none' where country = 'US'");
    }

    private TestUser american() throws Exception {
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
    private JsonNode order(TestUser renter) throws Exception {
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

    private ResultActions send(String body, String signature) throws Exception {
        return mvc.perform(post("/v1/payments/stripe/webhook")
                .header("Stripe-Signature", signature)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private void send(String type, ObjectNode object) throws Exception {
        var body = STRIPE.event(type, object);
        send(body, STRIPE.signature(body, FakeStripe.WEBHOOK_SECRET, 0)).andExpect(status().isOk());
    }

    /** Pays the order with $0.80 of tax, and Stripe says so; returns the payment's id. */
    private String paid(JsonNode topUp) throws Exception {
        var session = topUp.get("orderId").asString();
        var payment = STRIPE.pay(session, 80);
        send("checkout.session.completed", STRIPE.sessionObject(session));
        return payment;
    }

    /** What each account holds from the transactions that touched this renter: credits less debits, in cents. */
    private Map<String, Long> accounts(TestUser renter) {
        var sums = new TreeMap<String, Long>();
        jdbc.query(
                "select account, currency, sum(case direction when 'credit' then amount_paise else -amount_paise end)"
                        + " from billing.ledger_entries where txn_id in"
                        + " (select txn_id from billing.ledger_entries where owner_id = ?) group by 1, 2",
                rs -> {
                    assertThat(rs.getString(2)).isEqualTo("USD");
                    if (rs.getLong(3) != 0) {
                        sums.put(rs.getString(1), rs.getLong(3));
                    }
                },
                renter.id());
        return sums;
    }

    @Test
    void theTaxIsOwedAndNeverCreditAndAnEventCreditsOnce() throws Exception {
        var renter = american();
        var topUp = order(renter);
        assertThat(topUp.get("provider").asString()).isEqualTo("stripe");
        assertThat(topUp.get("currency").asString()).isEqualTo("USD");
        assertThat(topUp.get("checkoutUrl").asString()).startsWith("https://checkout.stripe.com/");
        assertThat(topUp.get("keyId").asString()).isEmpty();
        var session = topUp.get("orderId").asString();
        STRIPE.pay(session, 80);
        var body = STRIPE.event("checkout.session.completed", STRIPE.sessionObject(session));

        // Another secret, a changed body, and an event overheard six minutes ago: none is Stripe's.
        send(body, STRIPE.signature(body, "whsec_someone_elses", 0)).andExpect(status().isUnauthorized());
        send(body + " ", STRIPE.signature(body, FakeStripe.WEBHOOK_SECRET, 0)).andExpect(status().isUnauthorized());
        send(body, STRIPE.signature(body, FakeStripe.WEBHOOK_SECRET, 360)).andExpect(status().isUnauthorized());
        assertThat(accounts(renter)).isEmpty();

        send(body, STRIPE.signature(body, FakeStripe.WEBHOOK_SECRET, 0)).andExpect(status().isOk());
        send(body, STRIPE.signature(body, FakeStripe.WEBHOOK_SECRET, 0)).andExpect(status().isOk());
        send("checkout.session.async_payment_succeeded", STRIPE.sessionObject(session));
        mvc.perform(post("/v1/wallet/topups/" + topUp.get("id").asString() + "/check")
                        .header("Authorization", renter.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("paid"))
                .andExpect(jsonPath("$.tax").value(80))
                .andExpect(jsonPath("$.cardLast4").value("4242"));
        assertThat(accounts(renter))
                .isEqualTo(Map.of("gateway_clearing", -1080L, "renter_purchased", 1000L, "sales_tax", 80L));

        mvc.perform(get("/v1/wallet").header("Authorization", renter.bearer()))
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.boughtPaise").value(1000));
        var document = JSON.readTree(jdbc.queryForObject(
                "select document::text from billing.invoices where user_id = ?", String.class, renter.id()));
        assertThat(document.at("/totals/totalPaise").asLong()).isEqualTo(1080);
        assertThat(document.at("/totals/salesTax").asLong()).isEqualTo(80);
        assertThat(document.get("taxName").asString()).isEqualTo("Sales tax");
        assertThat(document.at("/buyer/name").asString()).isEqualTo("Grace Example");
        assertThat(document.at("/seller/gstin").isMissingNode()).isTrue();
        assertThat(context.getBean(InvoicePdf.class).render(document)).isNotEmpty();
    }

    /** Dollars are totalled by themselves, and India's GST files hold none of them. */
    @Test
    void noTotalAddsDollarsToRupeesAndIndiasTaxFilesHoldNone() throws Exception {
        var renter = american();
        var explorer = context.getBean(LedgerExplorer.class);
        var month = YearMonth.from(clock.instant().atZone(Periods.INDIA));
        long before = balance(explorer, "USD");
        paid(order(renter));
        assertThat(balance(explorer, "USD") - before).isGreaterThanOrEqualTo(1000);
        assertThat(explorer.currencies(null)).startsWith("INR").contains("USD");
        assertThat(explorer.currencies(renter.id())).containsExactly("USD");
        for (var currency : explorer.currencies(null)) {
            assertThat(explorer.trialBalance(clock.instant(), currency).balanced())
                    .as(currency)
                    .isTrue();
        }
        var number =
                jdbc.queryForObject("select number from billing.invoices where user_id = ?", String.class, renter.id());
        for (var export : context.getBeansOfType(TaxExport.class).values()) {
            if (List.of("invoice-register", "gstr1", "gstr1-csv").contains(export.name())) {
                var out = new ByteArrayOutputStream();
                export.write(month, out);
                assertThat(out.toString(StandardCharsets.UTF_8))
                        .as(export.name())
                        .doesNotContain(number);
            }
            if (export.name().equals("trial-balance")) {
                var totals = export.totals(month);
                assertThat(totals.get("debits USD")).isPositive().isEqualTo(totals.get("credits USD"));
            }
        }
    }

    private long balance(LedgerExplorer explorer, String currency) {
        return explorer.balances(clock.instant(), null, currency).stream()
                .filter(each -> each.account() == Account.RENTER_PURCHASED)
                .findFirst()
                .orElseThrow()
                .balancePaise();
    }

    @Test
    void comingBackFromStripesPageCreditsWithoutTheWebhookAndOnlyOncePaid() throws Exception {
        var renter = american();
        var topUp = order(renter);
        var check = "/v1/wallet/topups/" + topUp.get("id").asString() + "/check";
        mvc.perform(post(check).header("Authorization", renter.bearer()))
                .andExpect(jsonPath("$.status").value("pending"));
        mvc.perform(post(check).header("Authorization", american().bearer())).andExpect(status().isNotFound());
        STRIPE.pay(topUp.get("orderId").asString(), 0);
        mvc.perform(post(check).header("Authorization", renter.bearer()))
                .andExpect(jsonPath("$.status").value("paid"));
        assertThat(accounts(renter)).isEqualTo(Map.of("gateway_clearing", -1000L, "renter_purchased", 1000L));
    }

    @Test
    void aRefundTakesItsTaxBackWithIt() throws Exception {
        var renter = american();
        var payment = paid(order(renter));
        var admin = AuditTrail.Actor.system("test");
        for (long cents : new long[] {333, 667}) {
            var asked = refunds.request(renter.id(), Money.of(cents, "USD"), null);
            refunds.approve(asked.id(), Money.of(cents, "USD"), "asked for it back", admin);
            assertThat(refunds.find(asked.id()).orElseThrow().status()).isEqualTo("refunded");
        }
        var sent = STRIPE.posted.stream()
                .filter(form -> form.get("path").equals("/v1/refunds")
                        && form.get("payment_intent").equals(payment))
                .map(form -> form.get("amount"))
                .toList();
        assertThat(sent).as("$3.33 with $0.26 of tax, then the rest of both").containsExactly("359", "721");
        assertThat(accounts(renter)).isEmpty();

        assertThat(jdbc.queryForObject(
                        "select sum(total_paise) from billing.invoices where user_id = ? and kind = 'credit_note'",
                        Long.class,
                        renter.id()))
                .isEqualTo(1080);
    }

    /** Our copy of the answer was lost, and Stripe has forgotten the key: the refund already made is found by its receipt. */
    @Test
    void aRefundSentAgainAfterStripeForgotItsKeyIsTheSameRefund() throws Exception {
        var payment = paid(order(american()));
        var receipt = "rf_" + UUID.randomUUID().toString().replace("-", "");
        var first = stripe.refund(payment, Money.of(500, "USD"), receipt, UUID.randomUUID());
        STRIPE.forgetKeys();
        assertThat(stripe.refund(payment, Money.of(500, "USD"), receipt, UUID.randomUUID()))
                .isEqualTo(first);
        assertThat(stripe.refundsOf(payment)).hasSize(1);
    }

    @Test
    void aChargebackFreezesOnlyTheCreditAndALossTakesTheTaxToo() throws Exception {
        var renter = american();
        var payment = paid(order(renter));
        var dispute = "du_" + UUID.randomUUID();
        send("charge.dispute.created", STRIPE.dispute(dispute, payment, "needs_response", true));
        assertThat(accounts(renter))
                .isEqualTo(Map.of("gateway_clearing", -1080L, "disputes_frozen", 1000L, "sales_tax", 80L));
        send("charge.dispute.closed", STRIPE.dispute(dispute, payment, "lost", true));
        assertThat(accounts(renter)).isEmpty();
    }

    @Test
    void aCurrencyStripeWritesDifferentlyIsNeverMisread() {
        assertThat(StripeApi.amount(Money.of(500, "ISK"))).isEqualTo(50_000);
        assertThat(StripeApi.money(50_000, "isk")).isEqualTo(Money.of(500, "ISK"));
        assertThat(StripeApi.amount(Money.of(500, "JPY"))).isEqualTo(500);
        assertThat(StripeApi.takes(Money.of(1_230, "BHD"))).isTrue();
        assertThat(StripeApi.takes(Money.of(1_234, "BHD"))).isFalse();
        assertThat(StripeApi.takes(Money.of(100, "MGA"))).isFalse();
    }
}
