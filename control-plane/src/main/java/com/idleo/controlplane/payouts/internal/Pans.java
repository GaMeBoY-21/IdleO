package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.PayeeNames;
import com.idleo.controlplane.SanctionsScreening;
import com.idleo.controlplane.billing.VerifiedPans;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.payouts.TaxIdentity;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PANs (ADR 0040): a host's before their first payout, and a renter's before they buy past {@code
 * legal.payouts.renter-pan-above-paise} in a financial year. The person gives the PAN and the name exactly as on it;
 * the format is checked here (five letters, four digits, a letter, the fourth letter an individual's, a family's or a
 * business's), then the {@link PanVerifier}: verified, or an admin's to look at (a name that doesn't match, or no
 * provider yet), or rejected (no such PAN). Sealed at rest ({@link PanSeal}); only the last four characters are shown
 * anywhere but the tax export and an admin's audited look.
 *
 * <p>Outside India (ADR 0066) the same record is a host's name and, for a business, its own country's tax number ({@link
 * TaxIdentity}), sealed and shown the same way.
 */
@Service
class Pans implements VerifiedPans, PayeeNames {

    /** Outside India (ADR 0066): letters of any script, with the marks names have. */
    static final Pattern ANY_NAME = Pattern.compile("\\p{L}[\\p{L}\\p{M} .,'’-]{0,84}");

    /** As on the PAN: letters, spaces, dots, apostrophes and hyphens, 1 to 85 characters. */
    static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z .'-]{0,84}");

    private final JdbcClient jdbc;
    private final PanSeal seal;
    private final PanVerifier verifier;
    private final AuditTrail audit;
    private final Clock clock;
    private final PayoutsMetrics metrics;

    private final SanctionsScreening sanctions;

    Pans(
            JdbcClient jdbc,
            PanSeal seal,
            PanVerifier verifier,
            AuditTrail audit,
            Clock clock,
            PayoutsMetrics metrics,
            SanctionsScreening sanctions) {
        this.sanctions = sanctions;
        this.jdbc = jdbc;
        this.seal = seal;
        this.verifier = verifier;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
    }

    /**
     * A person's PAN as they may see it.
     *
     * @param holder individual or business
     * @param state review, verified or rejected
     * @param reason why it was rejected, or an admin's words, for the person
     */
    record Pan(
            UUID userId,
            String country,
            @Nullable String type,
            @Nullable String last4,
            String name,
            String holder,
            String state,
            String checked,
            String verifier,
            Instant submittedAt,
            @Nullable Instant decidedAt,
            @Nullable String decidedBy,
            @Nullable String reason,
            long version) {

        boolean verified() {
            return state.equals("verified");
        }

        /** An individual (P) or a family (H): the yearly threshold before tax is deducted applies to them. */
        boolean individual() {
            return holder.equals("individual");
        }
    }

    /** The PAN's shape is wrong; the message says how. */
    static final class Malformed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        final String field;

        Malformed(String field, String message) {
            super(message);
            this.field = field;
        }
    }

    /** The PAN is verified already: changing it goes through support. */
    static final class AlreadyVerified extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    static String normalise(String pan) {
        return pan == null ? "" : pan.strip().toUpperCase(Locale.ROOT);
    }

    static String normaliseName(String name) {
        return name == null ? "" : name.strip().replaceAll("\\s+", " ");
    }

    /**
     * Records the person's PAN and checks it.
     *
     * @throws Malformed when the PAN or the name isn't the right shape
     * @throws AlreadyVerified when a verified PAN is on record
     */
    @Transactional
    Pan submit(UUID userId, String rawPan, String rawName) {
        var pan = normalise(rawPan);
        var name = normaliseName(rawName);
        if (TaxIdentity.of("IN", "pan", pan).isEmpty()) {
            throw new Malformed(
                    "pan", "A PAN is 10 characters: five letters, four digits and a letter, like ABCPE1234F.");
        }
        if (!NAME.matcher(name).matches()) {
            throw new Malformed("name", "Write the name exactly as it is on the PAN card, in English letters.");
        }
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "pan:" + userId)
                .query((rs, n) -> null)
                .list();
        if (find(userId).filter(Pan::verified).isPresent()) {
            throw new AlreadyVerified();
        }
        var checked = verifier.verify(pan, name);
        var state = switch (checked) {
            case VERIFIED -> "verified";
            case INVALID -> "rejected";
            case NAME_MISMATCH, NOT_CHECKED -> "review";
        };
        var reason = switch (checked) {
            case INVALID -> "The Income Tax Department has no such PAN. Check it and give it again.";
            case NAME_MISMATCH -> "The name doesn't match the PAN's. We'll look at it.";
            default -> null;
        };
        var now = now();
        jdbc.sql("""
                        insert into payouts.pans
                            (user_id, pan_sealed, pan_lookup, pan_last4, name, holder, state, checked, verifier,
                             submitted_at, decided_at, decided_by, reason)
                        values (:userId, :sealed, :lookup, :last4, :name, :holder, :state, :checked, :verifier, :now,
                                :decidedAt, :decidedBy, :reason)
                        on conflict (user_id) do update set
                            pan_sealed = excluded.pan_sealed, pan_lookup = excluded.pan_lookup,
                            pan_last4 = excluded.pan_last4, name = excluded.name,
                            holder = excluded.holder, state = excluded.state, checked = excluded.checked,
                            verifier = excluded.verifier, submitted_at = excluded.submitted_at,
                            decided_at = excluded.decided_at, decided_by = excluded.decided_by,
                            reason = excluded.reason
                        """)
                .param("userId", userId)
                .param("sealed", seal.seal(userId, pan))
                .param("lookup", seal.lookup(pan))
                .param("last4", pan.substring(6))
                .param("name", name)
                .param("holder", pan.charAt(3) == 'P' || pan.charAt(3) == 'H' ? "individual" : "business")
                .param("state", state)
                .param("checked", checked.name().toLowerCase(Locale.ROOT))
                .param("verifier", verifier.name())
                .param("now", Timestamp.from(now))
                .param("decidedAt", state.equals("review") ? null : Timestamp.from(now))
                .param("decidedBy", state.equals("review") ? null : verifier.name())
                .param("reason", reason)
                .update();
        metrics.panChecked(state);
        // Whoever we might pay is compared with the sanctions lists as soon as we know their name (ADR 0066).
        sanctions.screen(userId, name);
        return find(userId).orElseThrow();
    }

    /**
     * Records who a host outside India is (ADR 0066): their name, which is screened, and a business's tax number when they
     * give one. Nobody here checks it against anything: the payout provider checks who the person is, on its own pages, and
     * pays nobody it hasn't.
     *
     * @throws Malformed when the name or the number isn't the right shape
     */
    @Transactional
    Pan name(UUID userId, String country, String rawName, @Nullable String taxType, @Nullable String taxNumber) {
        var name = normaliseName(rawName);
        if (country.equals("IN")) {
            throw new IllegalArgumentException("in India a person is named as on their PAN");
        }
        if (!ANY_NAME.matcher(name).matches()) {
            throw new Malformed("name", "Write your full name, or your business's, as it is on official papers.");
        }
        TaxIdentity number = null;
        if (taxNumber != null && !taxNumber.isBlank()) {
            number = TaxIdentity.of(country, taxType == null ? "" : taxType, taxNumber)
                    .orElseThrow(() -> new Malformed(
                            "taxNumber",
                            TaxIdentity.kinds(country).stream()
                                    .filter(kind -> kind.type().equals(taxType))
                                    .findFirst()
                                    .map(kind -> "isn't the right shape: " + kind.label() + "s look like "
                                            + kind.example() + ".")
                                    .orElse("isn't a kind of tax number we know in your country.")));
        }
        // Left empty, the number they gave before stays: they're carrying on, not taking it back.
        boolean keep = number == null
                && find(userId)
                        .filter(before -> before.country().equals(country))
                        .isPresent();
        jdbc.sql("""
                        insert into payouts.pans
                            (user_id, country, tax_type, pan_sealed, pan_lookup, pan_last4, name, holder, state, checked,
                             verifier, submitted_at, decided_at, decided_by)
                        values (:userId, :country, :type, :sealed, :lookup, :last4, :name, :holder, 'verified',
                                'not_checked', 'provider', :now, :now, 'provider')
                        on conflict (user_id) do update set
                            country = excluded.country, name = excluded.name, state = excluded.state,
                            checked = excluded.checked, verifier = excluded.verifier,
                            submitted_at = excluded.submitted_at, decided_at = excluded.decided_at,
                            decided_by = excluded.decided_by, reason = null,
                            tax_type = case when :keep then payouts.pans.tax_type else excluded.tax_type end,
                            pan_sealed = case when :keep then payouts.pans.pan_sealed else excluded.pan_sealed end,
                            pan_lookup = case when :keep then payouts.pans.pan_lookup else excluded.pan_lookup end,
                            pan_last4 = case when :keep then payouts.pans.pan_last4 else excluded.pan_last4 end,
                            holder = case when :keep then payouts.pans.holder else excluded.holder end
                        """)
                .param("userId", userId)
                .param("country", country)
                .param("keep", keep)
                .param("type", number == null ? null : number.type())
                .param("sealed", number == null ? null : seal.seal(userId, number.value()))
                .param("lookup", number == null ? null : seal.lookup(number.value()))
                .param("last4", number == null ? null : number.last4())
                .param("name", name)
                .param("holder", number == null ? "individual" : "business")
                .param("now", Timestamp.from(now()))
                .update();
        sanctions.screen(userId, name);
        return find(userId).orElseThrow();
    }

    @Override
    public List<Payee> after(@Nullable UUID after, int limit) {
        return jdbc.sql("""
                        select user_id, name from payouts.pans
                        where cast(:after as uuid) is null or user_id > cast(:after as uuid)
                        order by user_id limit :limit
                        """)
                .param("after", after)
                .param("limit", limit)
                .query((rs, n) -> new Payee(rs.getObject("user_id", UUID.class), rs.getString("name")))
                .list();
    }

    /** Fills the lookup value of up to {@code batch} PANs given before it existed, or by the release before. */
    int fillLookups(int batch) {
        var rows = jdbc.sql(
                        "select user_id, pan_sealed from payouts.pans where pan_lookup is null and pan_sealed is not null limit :batch")
                .param("batch", batch)
                .query((rs, n) -> Map.entry(rs.getObject("user_id", UUID.class), rs.getBytes("pan_sealed")))
                .list();
        rows.forEach(row -> jdbc.sql("""
                        update payouts.pans set pan_lookup = :lookup where user_id = :userId and pan_lookup is null
                        """)
                .param("lookup", seal.lookup(seal.open(row.getKey(), row.getValue())))
                .param("userId", row.getKey())
                .update());
        return rows.size();
    }

    Optional<Pan> find(UUID userId) {
        return jdbc.sql("select * from payouts.pans where user_id = :userId")
                .param("userId", userId)
                .query(Pans::pan)
                .optional();
    }

    @Override
    public boolean verified(UUID userId) {
        return find(userId)
                .filter(pan -> pan.country().equals("IN") && pan.verified())
                .isPresent();
    }

    /** The PAN itself, for the tax export and an admin's audited look; nothing else opens it. */
    Optional<String> full(UUID userId) {
        return jdbc.sql("select pan_sealed from payouts.pans where user_id = :userId and pan_sealed is not null")
                .param("userId", userId)
                .query((rs, n) -> rs.getBytes("pan_sealed"))
                .optional()
                .map(stored -> seal.open(userId, stored));
    }

    /**
     * An admin confirms a PAN in review (no provider yet, or a name that didn't match) or rejects it, with a reason,
     * audited in the same transaction.
     *
     * @throws IllegalArgumentException when it isn't waiting for an admin
     */
    @Transactional
    Pan decide(UUID userId, boolean verify, String reason, AuditTrail.Actor actor) {
        var before = find(userId).orElseThrow(() -> new IllegalArgumentException("This person has given no PAN."));
        if (!before.state().equals("review")) {
            throw new IllegalArgumentException("This PAN isn't waiting for review: it's " + before.state() + ".");
        }
        var state = verify ? "verified" : "rejected";
        jdbc.sql("""
                        update payouts.pans set state = :state, decided_at = :now, decided_by = :by, reason = :reason
                        where user_id = :userId and state = 'review'
                        """)
                .param("state", state)
                .param("now", Timestamp.from(now()))
                .param("by", actor.label())
                .param("reason", verify ? null : reason)
                .param("userId", userId)
                .update();
        audit.record(new AuditTrail.Entry(
                actor,
                verify ? "pan.verify" : "pan.reject",
                "user",
                userId.toString(),
                reason,
                Map.of("state", before.state()),
                Map.of("state", state)));
        metrics.panChecked(verify ? "verified_by_admin" : "rejected_by_admin");
        return find(userId).orElseThrow();
    }

    /** PANs and how they stand, their filters, orders and CSV (ADR 0052). */
    static final AdminListing LIST = AdminListing.of("verification-pans", AdminPermission.VERIFICATIONS_READ, true)
            .noBulk("Each is decided on its own, by a person who has read it.")
            .from("payouts.pans")
            .id("user_id")
            .sort("submittedAt", AdminListing.Type.TIME, "submitted_at")
            .sort("checked", AdminListing.Type.TEXT, "checked")
            .sortedBy("submittedAt", false)
            .filter("state", "state = cast(:state as text)")
            .csv("userId", "user_id")
            .csv("country", "country")
            .csv("type", "tax_type")
            .csv("pan", "pan_last4")
            .csv("name", "name")
            .csv("holder", "holder")
            .csv("state", "state")
            .csv("checked", "checked")
            .csv("submittedAt", "submitted_at")
            .build();

    AdminListing.Page<Pan> inReview(@Nullable String sort, @Nullable String cursor, @Nullable Integer limit) {
        return LIST.page(jdbc, AdminListing.Asked.of(sort, "state", "review"), cursor, limit, Pans::pan);
    }

    private static Pan pan(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        var decided = rs.getTimestamp("decided_at");
        return new Pan(
                rs.getObject("user_id", UUID.class),
                rs.getString("country"),
                rs.getString("tax_type"),
                rs.getString("pan_last4"),
                rs.getString("name"),
                rs.getString("holder"),
                rs.getString("state"),
                rs.getString("checked"),
                rs.getString("verifier"),
                rs.getTimestamp("submitted_at").toInstant(),
                decided == null ? null : decided.toInstant(),
                rs.getString("decided_by"),
                rs.getString("reason"),
                rs.getLong("version"));
    }

    private Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
