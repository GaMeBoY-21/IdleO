package com.idleo.controlplane.markets.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Countries;
import com.idleo.controlplane.LegalTexts;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.billing.internal.TestExchangeRates;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Countries (ADR 0066): India is open, every other is off, and a closed or sanctioned one takes nobody. */
@ControlPlaneTest
class MarketsTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    ApplicationContext context;

    @Autowired
    Markets markets;

    @AfterEach
    void indiaIsOpen() {
        jdbc.update("update markets.markets set renting = (country = 'IN'), hosting = (country = 'IN'),"
                + " legal_texts = case country when 'IN' then 'in' else 'none' end"
                + " where country in ('IN', 'US', 'DE')");
    }

    private static String side(String side) {
        return "{\"side\":\"" + side + "\",\"reason\":\"the tests say so\"}";
    }

    @Test
    void everyCountryHasAMarketAndOnlyIndiaIsOpen() {
        assertThat(markets.all())
                .extracting(Markets.Market::country)
                .containsExactlyInAnyOrderElementsOf(Countries.ALL);
        assertThat(markets.all().stream().filter(Markets.Market::open))
                .extracting(Markets.Market::country)
                .containsExactly("IN");
    }

    @Test
    void aClosedCountryTakesNoSignUpAndSaysSoPlainly() throws Exception {
        var visitor = TestUsers.signUpWithoutTerms(mvc);

        mvc.perform(put("/v1/me/region")
                        .header("Authorization", visitor.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"DE\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/country-not-open"))
                .andExpect(jsonPath("$.detail").value("IdleO isn't open in Germany yet."));
        mvc.perform(post("/v1/public/country-waitlist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"DE\",\"side\":\"renting\",\"email\":\"someone@example.com\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.leaveToken").isNotEmpty());
    }

    @Test
    void closingACountryRefusesNewBookingsAndNewLaptopsThere() throws Exception {
        var person = TestUsers.signUp(mvc);
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        for (var one : new String[] {"renting", "hosting"}) {
            mvc.perform(admin.as(post("/admin/v1/markets/IN/close"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(side(one)))
                    .andExpect(status().isOk());
        }

        mvc.perform(
                        post("/v1/sessions")
                                .header("Authorization", person.bearer())
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"templateId\":\"cuda-smoke-test\",\"maxPricePaisePerMin\":5,\"maxSpendPaise\":1000}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/country-not-open"));
        mvc.perform(post("/v1/hosts")
                        .header("Authorization", person.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"My laptop\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/country-not-open"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CU", "IR", "KP", "SY"})
    void aSanctionedCountryNeverOpensWhoeverAsks(String country) throws Exception {
        var admin = TestAdmins.signIn(mvc, jdbc, clock);

        mvc.perform(admin.as(post("/admin/v1/markets/" + country + "/open"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(side("renting")))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value("It's under comprehensive sanctions, so it can never be opened."));
        assertThatThrownBy(() -> jdbc.update(
                        "update markets.markets set renting = true, payment_provider = 'stripe', legal_texts = 'in'"
                                + " where country = ?",
                        country))
                .as("the database refuses it too")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("markets_never_sanctioned");
        var visitor = TestUsers.signUpWithoutTerms(mvc);
        mvc.perform(put("/v1/me/region")
                        .header("Authorization", visitor.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"" + country + "\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void theSanctionedCountriesAreTheDatabasesToo() {
        var check = jdbc.queryForObject(
                "select pg_get_constraintdef(oid) from pg_constraint where conname = 'markets_never_sanctioned'",
                String.class);
        for (var country : Countries.ALL) {
            assertThat(check.contains("'" + country + "'"))
                    .as(country)
                    .isEqualTo(Sanctions.COUNTRIES.contains(country));
        }
    }

    @Test
    void aCountryOpensOnlyOnceItsReady() throws Exception {
        TestExchangeRates.keep(context);
        var admin = TestAdmins.signIn(mvc, jdbc, clock);

        mvc.perform(admin.as(get("/admin/v1/markets/US")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.market.renting").value(false))
                .andExpect(jsonPath("$.rentingNeeds").isNotEmpty());
        mvc.perform(admin.as(post("/admin/v1/markets/US/open"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(side("renting")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("legal texts")));
    }

    @Test
    void productionRefusesToStartWithAnOpenCountryOnDrafts() {
        var draft = new LegalTexts(Map.of("in", new LegalTexts.TextSet("2026-10-draft", "1", "1", "1")));
        var ready = new LegalTexts(Map.of("in", new LegalTexts.TextSet("2027-01", "2027-01", "2027-01", "2027-01")));

        assertThatThrownBy(() -> OpenMarketsGuard.check(markets, draft)).hasMessageContaining("[IN]");
        assertThatThrownBy(() -> OpenMarketsGuard.check(markets, new LegalTexts(Map.of())))
                .hasMessageContaining("[IN]");
        OpenMarketsGuard.check(markets, ready);
    }
}
