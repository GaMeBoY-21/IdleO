package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Notices;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionCharges;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Each owner is told once what their machines earned in the week that ended, from Monday 9 am where they are (ADR 0026). */
@ControlPlaneTest
class WeeklyEarningsTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    SessionCharges charges;

    @Autowired
    CreditReservations reservations;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    WeeklyEarnings weekly;

    @Autowired
    MutableClock clock;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private static LocalDate lastWeek(String inIndia) {
        return WeeklyEarnings.lastWeek(
                LocalDateTime.parse(inIndia).atZone(AccountProfile.INDIA.zone()).toInstant(),
                AccountProfile.INDIA.zone());
    }

    @Test
    void aWeekIsToldFromNineOnTheMondayAfterIt() {
        assertThat(lastWeek("2026-12-07T08:59:59")).isEqualTo("2026-11-23");
        assertThat(lastWeek("2026-12-07T09:00:00")).isEqualTo("2026-11-30");
        assertThat(lastWeek("2026-12-13T23:59:59")).isEqualTo("2026-11-30");
        // It's Monday noon in India, and still Sunday where they are.
        assertThat(WeeklyEarnings.lastWeek(Instant.parse("2026-12-07T06:30:00Z"), ZoneId.of("America/New_York")))
                .isEqualTo("2026-11-23");
    }

    private UUID host(TestUser owner) throws Exception {
        var body = mvc.perform(post("/v1/hosts")
                        .header("Authorization", owner.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Laptop\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return UUID.fromString(
                JsonMapper.builder().build().readTree(body).get("id").asString());
    }

    private void earn(UUID hostId, long chargedPaise) throws Exception {
        var renter = TestUsers.signUp(mvc).id();
        TestCredit.grant(context, renter, 1_000);
        var sessionId = UUID.randomUUID();
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> reservations.reserve(renter, sessionId, Paise.of(600)));
        tx.executeWithoutResult(status -> charges.settle(new SessionCharges.Charge(
                sessionId,
                renter,
                UUID.randomUUID(),
                List.of(new SessionCharges.Part(hostId, Paise.of(chargedPaise))),
                Paise.of(600))));
    }

    @Test
    void anOwnerIsToldOnceWhatAllTheirMachinesEarnedAndOneWhoEarnedNothingIsNot() throws Exception {
        var owner = TestUsers.signUp(mvc);
        var idle = TestUsers.signUp(mvc);
        earn(host(owner), 500);
        earn(host(owner), 250);
        host(idle);

        // The Monday after the week these were earned in, whichever day the test runs.
        var now = clock.instant().atZone(AccountProfile.INDIA.zone());
        clock.advance(Duration.between(
                now, now.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).with(LocalTime.of(10, 0))));
        while (weekly.tellSome() > 0) {
            // Every other test's owner too, a batch a turn.
        }
        assertThat(weekly.tellSome()).isZero();

        var told = Notices.await(jdbc, owner.id(), "weekly-earnings", 1);
        assertThat(told).hasSize(1);
        assertThat(told.getFirst())
                .containsEntry("title", "You earned ₹6.00 last week")
                .containsEntry("link", "/earnings/")
                .containsEntry("site", "host");
        assertThat(told.getFirst().get("body").toString()).contains("on 2 machines");
        assertThat(Notices.of(jdbc, idle.id(), "weekly-earnings")).isEmpty();
        assertThat(jdbc.queryForObject(
                        "select bool_and(done_at is not null) from billing.earnings_zone_weeks where zone = 'Asia/Kolkata'",
                        Boolean.class))
                .isTrue();
    }
}
