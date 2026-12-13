package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.Countries;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.billing.StripeApi;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Hosts paid through Stripe Connect (ADR 0066), in test mode only for now. Each host has a connected account with Stripe's
 * Express dashboard (https://docs.stripe.com/api/accounts/create): Stripe's own pages ask who they are, check it, and take
 * their bank details, so no identity document or bank account reaches us. A payout is a transfer to that account
 * (https://docs.stripe.com/api/transfers), processed as soon as Stripe makes it; Stripe then pays it into their bank.
 */
@Component
class StripeConnect implements PayoutProvider {

    /**
     * Where a platform in any of these countries may pay people in the others
     * (https://docs.stripe.com/connect/cross-border-payouts): the EEA beside the EU, the UK, Switzerland, the US and Canada.
     */
    private static final Set<String> BESIDE_THE_EU = Set.of("IS", "LI", "NO", "GB", "CH", "US", "CA");

    private final StripeApi stripe;

    StripeConnect(StripeApi stripe) {
        this.stripe = stripe;
    }

    /** A connected account: whether it can be paid now, and whether the person still has something to give Stripe. */
    record Account(String id, boolean payable, boolean submitted, boolean needsMore) {}

    @Override
    public Markets.PayoutBy by() {
        return Markets.PayoutBy.STRIPE_CONNECT;
    }

    @Override
    public String title() {
        return "Stripe Connect";
    }

    @Override
    public boolean enabled() {
        return stripe.enabled();
    }

    @Override
    public boolean pays(Markets.Market market) {
        return (Countries.EU.contains(market.country()) || BESIDE_THE_EU.contains(market.country()))
                && StripeApi.takes(Money.zero(market.currency()));
    }

    /** Opens the person's account, once: {@code reference} is ours for it. */
    Account open(UUID userId, String country, String reference) {
        var form = new LinkedHashMap<String, String>();
        form.put("country", country);
        form.put("controller[fees][payer]", "application");
        form.put("controller[losses][payments]", "application");
        form.put("controller[stripe_dashboard][type]", "express");
        form.put("capabilities[transfers][requested]", "true");
        form.put("business_profile[product_description]", "Rents out spare GPU time on IdleO");
        form.put("metadata[user_id]", userId.toString());
        return account(asked(() -> stripe.post("/v1/accounts", form, reference)));
    }

    Account account(String id) {
        return account(asked(() -> stripe.get("/v1/accounts/" + StripeApi.encode(id), Map.of())));
    }

    /** A page of Stripe's for the person alone, usable once and for a few minutes: never sent or kept anywhere. */
    String onboarding(String accountId, String back) {
        var form = new LinkedHashMap<String, String>();
        form.put("account", accountId);
        form.put("type", "account_onboarding");
        form.put("return_url", back + "?payouts=back");
        form.put("refresh_url", back + "?payouts=again");
        return StripeApi.required(
                asked(() ->
                        stripe.post("/v1/account_links", form, UUID.randomUUID().toString())),
                "url");
    }

    static Account account(JsonNode account) {
        var requirements = account.path("requirements");
        return new Account(
                StripeApi.required(account, "id"),
                account.path("payouts_enabled").asBoolean(false)
                        && "active"
                                .equals(account.path("capabilities")
                                        .path("transfers")
                                        .asString("")),
                account.path("details_submitted").asBoolean(false),
                !requirements.path("currently_due").isEmpty()
                        || !requirements.path("past_due").isEmpty());
    }

    /**
     * The payout's id is the idempotency key, which Stripe may forget after a day, and the transfer's group: one sent again
     * later than that is first looked for there, so it's never paid twice.
     */
    @Override
    public Payout createPayout(String payoutId, String destination, Money net) {
        var earlier = asked(() -> stripe.all("/v1/transfers", Map.of("transfer_group", payoutId)));
        if (!earlier.isEmpty()) {
            return payout(earlier.getFirst());
        }
        var form = new LinkedHashMap<String, String>();
        form.put("amount", String.valueOf(StripeApi.amount(net)));
        form.put("currency", net.currencyCode().toLowerCase(java.util.Locale.ROOT));
        form.put("destination", destination);
        form.put("transfer_group", payoutId);
        form.put("description", "IdleO earnings");
        return payout(asked(() -> stripe.post("/v1/transfers", form, payoutId)));
    }

    @Override
    public Payout fetchPayout(String id) {
        return payout(asked(() -> stripe.get("/v1/transfers/" + StripeApi.encode(id), Map.of())));
    }

    @Override
    public List<Payout> payouts(Instant from, Instant to) {
        return asked(() -> stripe.all(
                        "/v1/transfers",
                        Map.of(
                                "created[gte]", String.valueOf(from.getEpochSecond()),
                                "created[lte]", String.valueOf(to.getEpochSecond()))))
                .stream()
                .map(StripeConnect::payout)
                .toList();
    }

    private static Payout payout(JsonNode transfer) {
        var money = StripeApi.money(transfer.path("amount").asLong(), StripeApi.required(transfer, "currency"));
        return new Payout(
                StripeApi.required(transfer, "id"),
                money.minorUnits(),
                money.currencyCode(),
                transfer.path("reversed").asBoolean(false) ? "reversed" : "processed",
                StripeApi.optional(transfer, "transfer_group"),
                StripeApi.idOf(transfer, "destination"),
                null,
                null,
                null,
                null,
                Instant.ofEpochSecond(transfer.path("created").asLong()));
    }

    /**
     * Stripe's errors as every provider's. Too little in our Stripe balance isn't the host's doing: it's tried again, as
     * RazorpayX queues one, rather than sent back to their earnings. Stripe answers the same key the same way for a day, so
     * such a payout goes a day later: late, and never twice.
     */
    private static <T> T asked(Supplier<T> call) {
        try {
            return call.get();
        } catch (StripeApi.Refused e) {
            if (e.status() == 409 || "balance_insufficient".equals(e.code())) {
                throw new Unreachable(String.valueOf(e.getMessage()), e);
            }
            throw new Refused(e.status(), e.code(), e.code(), String.valueOf(e.getMessage()));
        } catch (StripeApi.Unreachable e) {
            throw new Unreachable(String.valueOf(e.getMessage()), e);
        }
    }
}
