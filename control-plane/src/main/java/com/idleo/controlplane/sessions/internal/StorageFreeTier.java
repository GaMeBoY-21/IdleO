package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ControlRoom;
import com.idleo.controlplane.Problem;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;

/**
 * Keeps a development stack on a real bucket inside R2's free tier (docs/runbooks/real-services.md): what's stored, and the
 * writes and lists of the day ("Class A"). What's stored is the uploads {@code sessions.uploads} has, a pending one at its
 * whole size, and everything else the last listing found ({@link StorageFreeTierListing}). Off, as in production and on
 * MinIO, it counts and refuses nothing.
 */
@Component
@EnableConfigurationProperties(StorageFreeTierProperties.class)
class StorageFreeTier implements ControlRoom.HealthSource, ExecutionInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StorageFreeTier.class);

    /** One upload at a time is let in, so two at once can't both take the last of the room. */
    private static final String LOCK = "storage-free-tier";

    private final StorageFreeTierProperties properties;
    private final JdbcClient jdbc;
    private final TransactionTemplate own;
    private final Clock clock;

    StorageFreeTier(
            StorageFreeTierProperties properties,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.clock = clock;
        // A request is made whatever the caller's transaction does afterwards, so it's counted in one of its own.
        this.own = new TransactionTemplate(transactionManager);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    boolean on() {
        return properties.maxStored() != null;
    }

    private long most() {
        return Objects.requireNonNull(properties.maxStored()).toBytes();
    }

    /** Refuses the request if {@code more} bytes don't fit, or the day's writes and lists are used up. */
    void requireRoom(long more) {
        if (!on()) {
            return;
        }
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lock, 0))")
                .param("lock", LOCK)
                .query(Object.class)
                .single();
        if (classAToday() >= properties.classAPerDay()) {
            throw operationsUsed();
        }
        var stored = stored().orElseThrow(() -> ApiProblem.of(
                Problem.STORAGE_FULL, "Test storage is still being counted after the start; try again in a minute."));
        if (stored + more > most()) {
            throw ApiProblem.of(
                    Problem.STORAGE_FULL,
                    "Test storage is full; files are cleared after 7 days. It holds " + gb(stored) + " of " + gb(most())
                            + ".");
        }
        if (stored + more >= properties.warnStored().toBytes()) {
            log.warn("Test storage is nearly full: {} of {}", gb(stored + more), gb(most()));
        }
    }

    /** Whether more is stored than may be. */
    boolean over() {
        return on() && stored().map(stored -> stored > most()).orElse(false);
    }

    /** Counts {@code operations} writes or lists about to be made; refuses them if the day hasn't that many left. */
    void spend(long operations) {
        if (!on() || operations == 0) {
            return;
        }
        var counted = own.execute(status -> jdbc.sql("""
                        insert into sessions.storage_operations as today (day, class_a)
                        select :day, :operations where :operations <= :most
                        on conflict (day) do update set class_a = today.class_a + excluded.class_a
                        where today.class_a + excluded.class_a <= :most
                        """)
                .param("day", today())
                .param("operations", operations)
                .param("most", properties.classAPerDay())
                .update());
        if (counted == null || counted == 0) {
            log.warn("Test storage has had its {} writes and lists for today; refused", properties.classAPerDay());
            throw operationsUsed();
        }
    }

    /** Keeps a listing: what it found beside our uploads, and the agents' writes since the last, already made. */
    void listed(long otherBytes, long writes, Instant at) {
        own.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into sessions.storage_listings (other_bytes, listed_at) values (:bytes, :at)
                            on conflict (only_one) do update set other_bytes = excluded.other_bytes, listed_at = excluded.listed_at
                            """)
                    .param("bytes", otherBytes)
                    .param("at", Timestamp.from(at))
                    .update();
            jdbc.sql("""
                            insert into sessions.storage_operations as today (day, class_a) values (:day, :writes)
                            on conflict (day) do update set class_a = today.class_a + excluded.class_a
                            """).param("day", today()).param("writes", writes).update();
        });
        stored().filter(stored -> stored >= properties.warnStored().toBytes())
                .ifPresent(stored -> log.warn("Test storage is nearly full: {} of {}", gb(stored), gb(most())));
    }

    Optional<Instant> lastListed() {
        return jdbc.sql("select listed_at from sessions.storage_listings")
                .query(Timestamp.class)
                .optional()
                .map(Timestamp::toInstant);
    }

    /** The bytes stored; empty until the bucket has been listed once. */
    private Optional<Long> stored() {
        return jdbc.sql("""
                        select other_bytes + (select coalesce(sum(size_bytes), 0) from sessions.uploads
                                              where status in ('pending', 'ready'))
                        from sessions.storage_listings
                        """).query(Long.class).optional();
    }

    private long classAToday() {
        return jdbc.sql("select class_a from sessions.storage_operations where day = :day")
                .param("day", today())
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private ApiProblem operationsUsed() {
        return ApiProblem.of(
                Problem.STORAGE_FULL,
                "Test storage has had its " + properties.classAPerDay()
                        + " writes and lists for today; it takes more after midnight UTC.");
    }

    /** Decimal gigabytes, the smaller of the two, as the limits are: inside the free tier whichever Cloudflare counts in. */
    private static String gb(long bytes) {
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1e9);
    }

    @Override
    public List<ControlRoom.Check> checks(Instant now) {
        if (!on()) {
            return List.of();
        }
        long stored = stored().orElse(0L);
        long operations = classAToday();
        return List.of(
                new ControlRoom.Check(
                        "test storage",
                        stored < properties.warnStored().toBytes(),
                        gb(stored) + " of " + gb(most()) + "; files are cleared after 7 days"),
                new ControlRoom.Check(
                        "test storage requests",
                        operations < properties.classAPerDay() * 4 / 5,
                        operations + " of " + properties.classAPerDay() + " writes and lists today"));
    }

    /**
     * Every request our own client sends, each retry too. Reads and deletes aren't Class A
     * (https://developers.cloudflare.com/r2/pricing/); anything that isn't plainly one of those counts as it.
     */
    @Override
    public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
        var operation = attributes.getAttribute(SdkExecutionAttribute.OPERATION_NAME);
        if (operation.startsWith("Get")
                || operation.startsWith("Head")
                || operation.equals("DeleteObject")
                || operation.equals("AbortMultipartUpload")) {
            return;
        }
        try {
            spend(1);
        } catch (ApiProblem used) {
            throw SdkClientException.create("Test storage has had its writes and lists for today", used);
        }
    }
}
