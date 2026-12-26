package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.Countries;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.WorkQueue;
import com.idleo.controlplane.identity.AdminRecords;
import com.idleo.controlplane.identity.Approvals;
import com.idleo.controlplane.identity.Side;
import com.idleo.controlplane.markets.internal.SanctionsFiles.ListName;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** What the markets module gives the console (ADR 0066): its approvals, its records' versions, its list and its inbox. */
@Configuration(proxyBeanMethods = false)
class MarketsConfiguration {

    @Bean
    Approvals.GatedAction openMarket(MarketStore markets) {
        return Approvals.action(
                AdminMarketsController.OPEN,
                AdminPermission.MARKETS_CHANGE,
                Approvals.Cooling.ACCESS,
                params ->
                        "open " + country(params) + " for " + params.get("side").asString(),
                run -> markets.open(
                        run.params().get("country").asString(),
                        Side.valueOf(run.params().get("side").asString().toUpperCase(Locale.ROOT)),
                        run.reason(),
                        run.actor()));
    }

    @Bean
    Approvals.GatedAction changeMarket(MarketStore markets) {
        return Approvals.action(
                AdminMarketsController.CHANGE,
                AdminPermission.MARKETS_CHANGE,
                Approvals.Cooling.ACCESS,
                params -> "change " + country(params) + "'s settings",
                run -> markets.change(
                        run.params().get("country").asString(),
                        new MarketStore.Settings(
                                Markets.of(
                                        Markets.PaymentBy.class,
                                        run.params().get("paymentProvider").asString()),
                                Markets.of(
                                        Markets.PayoutBy.class,
                                        run.params().get("payoutProvider").asString()),
                                Markets.of(
                                        Markets.TaxBy.class,
                                        run.params().get("taxRules").asString()),
                                Locale.forLanguageTag(
                                        run.params().get("language").asString()),
                                run.params().get("legalTexts").asString()),
                        run.reason(),
                        run.actor()));
    }

    private static String country(JsonNode params) {
        return Countries.name(params.get("country").asString(), Locale.ENGLISH);
    }

    @Bean
    AdminRecords marketRecords(JdbcClient jdbc) {
        Function<Map<String, String>, OptionalLong> market =
                variables -> jdbc.sql("select version from markets.markets where country = :country")
                        .param("country", variables.getOrDefault("country", ""))
                        .query(Long.class)
                        .optional()
                        .map(OptionalLong::of)
                        .orElse(OptionalLong.empty());
        return () -> Map.of(
                "market",
                market,
                "sanctions_match",
                AdminRecords.byId(jdbc, "id", "select version from markets.sanctions_matches where id = :id"));
    }

    @Bean
    AdminListing sanctionsMatchesListing() {
        return AdminSanctionsController.LIST;
    }

    /** Matches nobody has decided (ADR 0053): someone's payouts wait for each. */
    @Bean
    WorkQueue sanctionsWorkQueue(JdbcClient jdbc) {
        return new WorkQueue() {
            @Override
            public String type() {
                return "sanctions";
            }

            @Override
            public AdminPermission permission() {
                return AdminPermission.SANCTIONS_READ;
            }

            @Override
            public List<Item> open() {
                return jdbc.sql("select * from markets.sanctions_matches where state = 'open'")
                        .query((rs, n) -> new Item(
                                rs.getString("id"),
                                "user",
                                rs.getObject("user_id", UUID.class),
                                rs.getObject("user_id", UUID.class),
                                "Name on the " + ListName.titleOf(rs.getString("list")) + " list",
                                "/admin/sanctions/?id=" + rs.getString("id"),
                                "sanctions",
                                rs.getTimestamp("found_at").toInstant(),
                                null,
                                false,
                                null,
                                null,
                                false))
                        .list();
            }
        };
    }
}
