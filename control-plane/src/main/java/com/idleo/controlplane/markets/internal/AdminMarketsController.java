package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Matches;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.Approvals;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.Side;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The console's countries (ADR 0066). Closing one is immediate, with a factor and a reason; opening one, or changing what it
 * uses, is a request another admin approves, and is refused, saying what's missing, until the country is ready.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/admin/v1/markets")
class AdminMarketsController {

    static final String OPEN = "market.open";
    static final String CHANGE = "market.change";

    private final MarketStore markets;
    private final Readiness readiness;
    private final Waitlist waitlist;
    private final Approvals approvals;
    private final AuditTrail audit;

    AdminMarketsController(
            MarketStore markets, Readiness readiness, Waitlist waitlist, Approvals approvals, AuditTrail audit) {
        this.markets = markets;
        this.readiness = readiness;
        this.waitlist = waitlist;
        this.approvals = approvals;
        this.audit = audit;
    }

    /**
     * One country.
     *
     * @param sanctioned it's under comprehensive sanctions, so it never opens
     * @param limits what people there go without on the sides it's open for, such as "Free credit only" while it's open
     *     with no keys for whoever takes its payments; empty when they go without nothing
     */
    record AdminMarket(
            String country,
            boolean renting,
            boolean hosting,
            boolean sanctioned,
            String currency,
            String paymentProvider,
            String payoutProvider,
            String taxRules,
            String language,
            String legalTexts,
            List<String> limits,
            @Nullable Instant changedAt,
            long version) {}

    record AdminMarkets(List<AdminMarket> items) {}

    /**
     * One country, and what it would take to open it.
     *
     * @param rentingNeeds what's missing before people there may rent, in sentences; empty when nothing is
     * @param rentingWaiting how many people asked to be told
     */
    record AdminMarketDetail(
            AdminMarket market,
            List<String> rentingNeeds,
            List<String> hostingNeeds,
            long rentingWaiting,
            long hostingWaiting) {}

    @RequiresPermission(AdminPermission.MARKETS_READ)
    @GetMapping
    AdminMarkets list() {
        return new AdminMarkets(markets.list().stream().map(this::view).toList());
    }

    @RequiresPermission(AdminPermission.MARKETS_READ)
    @GetMapping("/{country}")
    AdminMarketDetail get(@PathVariable String country) {
        var stored = found(country);
        return new AdminMarketDetail(
                view(stored),
                readiness.missing(stored.market(), Side.RENTING),
                readiness.missing(stored.market(), Side.HOSTING),
                waitlist.waiting(country, Side.RENTING),
                waitlist.waiting(country, Side.HOSTING));
    }

    record MarketSideRequest(
            @NotBlank @Matches("renting|hosting") @Schema(allowableValues = {"renting", "hosting"})
            String side,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {

        Side asSide() {
            return Side.valueOf(side.toUpperCase(Locale.ROOT));
        }
    }

    /** Asks to open the country for renting or hosting: 202 with the request; 409 saying what's missing when it isn't ready. */
    @RequiresPermission(value = AdminPermission.MARKETS_CHANGE, record = "market")
    @PostMapping("/{country}/open")
    ResponseEntity<Approvals.AdminApproval> open(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable String country,
            @Valid @RequestBody MarketSideRequest request) {
        var market = found(country).market();
        if (request.asSide() == Side.RENTING ? market.renting() : market.hosting()) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "It's open for " + request.side() + " already.");
        }
        var missing = readiness.missing(market, request.asSide());
        if (!missing.isEmpty()) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, String.join(" ", missing));
        }
        return approvals.submit(
                admin,
                OPEN,
                "market",
                country,
                Map.of("country", country, "side", request.side()),
                List.of(new Approvals.ApprovalChange(country + " " + request.side(), "closed", "open")),
                request.reason());
    }

    /** Closes the country for renting or hosting now: nobody new signs up, books or lists there. */
    @RequiresPermission(value = AdminPermission.MARKETS_CHANGE, record = "market")
    @PostMapping("/{country}/close")
    AdminMarket close(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable String country,
            @Valid @RequestBody MarketSideRequest request) {
        found(country);
        markets.close(country, request.asSide(), request.reason(), audit.admin(admin));
        return view(found(country));
    }

    record MarketSettingsRequest(
            @NotBlank @Schema(allowableValues = {"none", "razorpay", "stripe"}) @Matches("none|razorpay|stripe")
            String paymentProvider,

            @NotBlank
            @Schema(allowableValues = {"none", "razorpayx", "stripe-connect"})
            @Matches("none|razorpayx|stripe-connect")
            String payoutProvider,

            @NotBlank @Schema(allowableValues = {"none", "india", "stripe-tax"}) @Matches("none|india|stripe-tax")
            String taxRules,

            @NotBlank @Matches("[a-z]{2,3}(-[A-Za-z0-9]{2,8})*")
            String language,

            @NotBlank @Matches("[a-z0-9-]{2,20}") String legalTexts,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {}

    /** Asks to change what a closed country uses: its providers, tax rules, language and legal texts. */
    @RequiresPermission(value = AdminPermission.MARKETS_CHANGE, record = "market")
    @PostMapping("/{country}/settings")
    ResponseEntity<Approvals.AdminApproval> change(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable String country,
            @Valid @RequestBody MarketSettingsRequest request) {
        var market = found(country).market();
        if (market.open()) {
            throw ApiProblem.of(
                    Problem.ACTION_REFUSED, "Close the country first: an open one's providers and texts don't change.");
        }
        var asked = new MarketStore.Settings(
                Markets.of(Markets.PaymentBy.class, request.paymentProvider()),
                Markets.of(Markets.PayoutBy.class, request.payoutProvider()),
                Markets.of(Markets.TaxBy.class, request.taxRules()),
                Locale.forLanguageTag(request.language()),
                request.legalTexts());
        var before = MarketStore.described(new MarketStore.Settings(
                market.paymentProvider(),
                market.payoutProvider(),
                market.taxRules(),
                market.language(),
                market.legalTexts()));
        var changes = new ArrayList<Approvals.ApprovalChange>();
        MarketStore.described(asked).forEach((name, value) -> {
            if (!value.equals(before.get(name))) {
                changes.add(new Approvals.ApprovalChange(country + " " + name, before.get(name), value));
            }
        });
        if (changes.isEmpty()) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "That's what it uses already.");
        }
        var params = new java.util.LinkedHashMap<String, Object>(MarketStore.described(asked));
        params.put("country", country);
        return approvals.submit(admin, CHANGE, "market", country, params, changes, request.reason());
    }

    private MarketStore.Stored found(String country) {
        return markets.stored(country)
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no country " + country + "."));
    }

    private AdminMarket view(MarketStore.Stored stored) {
        var market = stored.market();
        return new AdminMarket(
                market.country(),
                market.renting(),
                market.hosting(),
                Sanctions.COUNTRIES.contains(market.country()),
                market.currency().getCurrencyCode(),
                market.paymentProvider().code(),
                market.payoutProvider().code(),
                market.taxRules().code(),
                market.language().toLanguageTag(),
                market.legalTexts(),
                readiness.limits(market),
                stored.changedAt(),
                stored.version());
    }
}
