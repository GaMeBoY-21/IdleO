package com.idleo.controlplane.payouts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestRazorpayConfiguration;
import com.idleo.controlplane.TestTime;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionCharges;
import com.idleo.controlplane.billing.internal.TestCredit;
import com.idleo.controlplane.billing.internal.TestExchangeRates;
import com.idleo.controlplane.payouts.TaxIdentity;
import com.idleo.controlplane.payouts.internal.Payees.Owner;
import com.idleo.controlplane.stripe.FakeStripe;
import java.time.Duration;
import java.util.List;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A host in Germany paid through Stripe Connect (ADR 0066): Stripe's pages say who they are, only Stripe's word makes the
 * account payable, and their euros reach it once.
 */
@ControlPlaneTest
class StripePayoutTests {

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
    PayoutService payouts;

    @BeforeEach
    void openGermany() {
        // Rates are current for seven days, by date, and earning() moves the clock seven days and five minutes: kept as
        // of
        // five minutes from now, they're still current then, even just before midnight.
        clock.advance(Duration.ofMinutes(5));
        TestExchangeRates.keep(context);
        clock.reset();
        STRIPE.clock = clock;
        jdbc.update("update markets.markets set renting = true, hosting = true, legal_texts = 'in',"
                + " payout_provider = 'stripe-connect' where country = 'DE'");
    }

    @AfterEach
    void closeGermany() {
        clock.reset();
        jdbc.update("update markets.markets set renting = false, hosting = false, legal_texts = 'none',"
                + " payout_provider = 'none' where country = 'DE'");
    }

    private void inGermany(String bearer) throws Exception {
        mvc.perform(put("/v1/me/region")
                        .header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"DE\",\"timeZone\":\"Europe/Berlin\"}"))
                .andExpect(status().isOk());
    }

    /** A host in Germany whose laptop earned €8.00, past its dispute window. */
    private Owner earning() throws Exception {
        var payees = new Payees(mvc, context);
        var subject = "german-" + UUID.randomUUID();
        var email = subject + "@example.com";
        var user = TestUsers.signUpAs(mvc, subject, email, Payees.LIFETIME);
        var owner = new Owner(subject, email, user.id(), null);
        inGermany(owner.bearer(clock));
        owner = new Owner(subject, email, user.id(), payees.machine(owner, "Berlin laptop"));
        var renter = TestUsers.signUpLasting(mvc, Payees.LIFETIME);
        inGermany(renter.bearer());
        TestCredit.grant(context, renter.id(), 2_000);
        var session = UUID.randomUUID();
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.executeWithoutResult(status ->
                context.getBean(CreditReservations.class).reserve(renter.id(), session, Money.of(1_100, "EUR")));
        var host = owner.hostId();
        tx.executeWithoutResult(status -> context.getBean(SessionCharges.class)
                .settle(new SessionCharges.Charge(
                        session,
                        renter.id(),
                        UUID.randomUUID(),
                        List.of(new SessionCharges.Part(host, Money.of(1_000, "EUR"))),
                        Money.of(100, "EUR"))));
        clock.advance(PayoutsTests.PAST_WINDOW);
        return owner;
    }

    private ResultActions onboard(Owner owner, String name) throws Exception {
        return mvc.perform(post("/v1/payout-details/onboarding")
                .header("Authorization", owner.bearer(clock))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"taxType\":\"vat\",\"taxNumber\":\"DE 123 456 789\"}"));
    }

    private String accountOf(Owner owner) {
        return jdbc.queryForObject(
                "select fund_account_id from payouts.methods where user_id = ?", String.class, owner.id());
    }

    /** Stripe says the account changed. */
    private ResultActions told(String account, boolean satisfied, String secret) throws Exception {
        var body = STRIPE.event("account.updated", STRIPE.verify(account, satisfied));
        return mvc.perform(post("/v1/payouts/stripe/webhook")
                .header("Stripe-Signature", STRIPE.signature(body, secret, 0))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void theirEurosReachTheirStripeAccountOnceItCanBePaidAndOnlyOnce() throws Exception {
        var owner = earning();
        onboard(owner, "Jürgen Müller")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.startsWith("https://connect.stripe.com/")));
        var account = accountOf(owner);
        onboard(owner, "Jürgen Müller").andExpect(status().isOk());
        assertThat(accountOf(owner)).as("the same account, to carry on").isEqualTo(account);
        mvc.perform(post("/v1/payout-details/onboarding")
                        .header("Authorization", owner.bearer(clock))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Jürgen Müller\"}"))
                .andExpect(status().isOk());
        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).notPaid())
                .isEqualTo(PayoutService.NotPaid.NO_METHOD);

        told(account, true, FakeStripe.WEBHOOK_SECRET).andExpect(status().isUnauthorized());
        told(account, true, FakeStripe.CONNECT_WEBHOOK_SECRET).andExpect(status().isOk());
        mvc.perform(get("/v1/payout-details").header("Authorization", owner.bearer(clock)))
                .andExpect(jsonPath("$.provider").value("stripe-connect"))
                .andExpect(jsonPath("$.account").value("ready"))
                .andExpect(jsonPath("$.payee.name").value("Jürgen Müller"))
                .andExpect(jsonPath("$.payee.taxLast4").value("6789"))
                .andExpect(jsonPath("$.pan").doesNotExist());

        var payout = payouts.create(owner.id(), "weekly", null, Paise.of(100)).payout();
        assertThat(payout).isNotNull();
        payouts.send(payout.id());
        var paid = payouts.find(payout.id()).orElseThrow();
        assertThat(paid.status()).isEqualTo("processed");
        assertThat(paid.net()).as("nothing kept back for India's tax").isEqualTo(Money.of(800, "EUR"));
        assertThat(STRIPE.transfersFor(payout.id().toString())).singleElement().satisfies(transfer -> {
            assertThat(transfer.get("amount").asLong()).isEqualTo(800);
            assertThat(transfer.get("currency").asString()).isEqualTo("eur");
            assertThat(transfer.get("destination").asString()).isEqualTo(account);
        });
        // The answer was lost and Stripe forgot the key: the transfer already made is found.
        STRIPE.forgetKeys();
        context.getBean(StripeConnect.class).createPayout(payout.id().toString(), account, paid.net());
        assertThat(STRIPE.transfersFor(payout.id().toString())).hasSize(1);
        assertThat(Payees.balance(jdbc, "payouts_paid", owner.id())).isEqualTo(800);
        assertThat(Payees.balance(jdbc, "host_payable", owner.id())).isZero();

        // It left the balance Stripe settles to our bank: matched there with the ledger's entry that paid the host.
        var settlement = STRIPE.settle("eur");
        STRIPE.carryTransfer(settlement, payout.id().toString());
        STRIPE.arrive(settlement, "paid");
        var admin = TestAdmins.signIn(mvc, jdbc, clock, Payees.LIFETIME);
        mvc.perform(admin.as(post("/admin/v1/settlements/fetch"))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"matching the transfer\"}"))
                .andExpect(status().isOk());
        mvc.perform(admin.as(get("/admin/v1/settlements/" + settlement)))
                .andExpect(jsonPath("$.provider").value("stripe"))
                .andExpect(jsonPath("$.state").value("matched"))
                .andExpect(jsonPath("$.amountPaise").value(-800))
                .andExpect(jsonPath("$.transfersPaise").value(800));
        mvc.perform(admin.as(get("/admin/v1/settlement-items").param("settlement", settlement)))
                .andExpect(jsonPath("$.items[0].type").value("transfer"))
                .andExpect(jsonPath("$.items[0].ourPaise").value(800))
                .andExpect(jsonPath("$.items[0].ourCurrency").value("EUR"));

        told(account, false, FakeStripe.CONNECT_WEBHOOK_SECRET).andExpect(status().isOk());
        mvc.perform(get("/v1/payouts/summary").header("Authorization", owner.bearer(clock)))
                .andExpect(jsonPath("$.blockedBy").value("needs_more"));
        assertThat(context.getBean(Statements.class)
                        .pdf(context.getBean(Statements.class)
                                .of(owner.id(), com.idleo.controlplane.billing.FinancialYear.of(clock.instant()))))
                .isNotEmpty();
    }

    @Test
    void aNameOnASanctionsListHoldsThePayoutOutsideIndiaToo() throws Exception {
        jdbc.update(
                "insert into markets.sanctions_imports (list, entries, sha256, imported_at)"
                        + " values ('eu', 1, repeat('0', 64), ?) on conflict (list) do nothing",
                TestTime.sqlNow());
        jdbc.update("insert into markets.sanctions_names (list, entry_ref, name, key, kind)"
                + " values ('eu', 'EU.1.1', 'Beispiel, Ganz Gelistet', 'beispiel ganz gelistet', 'person')"
                + " on conflict do nothing");
        var owner = earning();
        onboard(owner, "Ganz Gelistet Beispiel").andExpect(status().isOk());
        told(accountOf(owner), true, FakeStripe.CONNECT_WEBHOOK_SECRET).andExpect(status().isOk());
        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).notPaid())
                .isEqualTo(PayoutService.NotPaid.SANCTIONS_REVIEW);
    }

    @Test
    void whereNobodyPaysHostsALaptopCantBeListedAndItSaysWhy() throws Exception {
        jdbc.update("update markets.markets set hosting = false, payout_provider = 'none' where country = 'DE'");
        var user = TestUsers.signUp(mvc);
        inGermany(user.bearer());
        mvc.perform(post("/v1/hosts")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Berlin laptop\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail")
                        .value("Nobody we work with can pay hosts in Germany yet, so a laptop there can't be listed."));
    }

    @Test
    void aTaxNumberNeedsItsCountrysShapeAndCheckDigitAndIsNeverPrintedWhole() {
        assertThat(TaxIdentity.of("AU", "abn", "51 824 753 556")).isPresent();
        assertThat(TaxIdentity.of("AU", "abn", "51 824 753 557"))
                .as("wrong check digit")
                .isEmpty();
        assertThat(TaxIdentity.of("US", "ein", "123456789").orElseThrow().value())
                .isEqualTo("12-3456789");
        assertThat(TaxIdentity.of("DE", "vat", "FR12345678901")).isEmpty();
        assertThat(TaxIdentity.of("IN", "pan", "abcpe1234f").orElseThrow().toString())
                .isEqualTo("IN pan …234F");
    }
}
