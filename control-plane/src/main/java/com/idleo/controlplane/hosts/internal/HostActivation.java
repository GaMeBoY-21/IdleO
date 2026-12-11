package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.hosts.HostStandingChanged;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Activating and suspending hosts, by operator command (ADR 0015) or from the admin console (ADR 0027), until
 * onboarding's benchmark and canary job exist. Both call these methods. Every change is
 * an append-only row in {@code hosts.status_changes} and one in the audit log, in the same transaction; asking for
 * the status a host already has changes nothing.
 */
@Service
class HostActivation {

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final AuditTrail audit;
    private final ApplicationEventPublisher events;

    HostActivation(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            IdGenerator ids,
            Clock clock,
            AuditTrail audit,
            ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ids = ids;
        this.clock = clock;
        this.audit = audit;
        this.events = events;
    }

    /** The outcome: {@code changed} is false when the host already had that status. */
    record Change(UUID hostId, String from, String to, boolean changed) {}

    /** Refused; nothing changed. */
    static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    /**
     * Activates a host. Refused unless it has a valid, unrevoked certificate, a listing, and at least one
     * reported GPU that isn't gone.
     */
    Change activate(UUID hostId, String reason, AuditTrail.Actor actor) {
        return change(hostId, HostStatus.ACTIVE, reason, actor);
    }

    /** Suspends a host: its agent is refused at its next connection (ADR 0011). */
    Change suspend(UUID hostId, String reason, AuditTrail.Actor actor) {
        return change(hostId, HostStatus.SUSPENDED, reason, actor);
    }

    /**
     * Makes a host our own test machine (ADR 0069): it may connect with a simulated GPU, and only {@code renterId}'s jobs are
     * ever offered to it. Only a host no agent has connected from yet: a real machine is never made one.
     */
    void makeTestMachine(UUID hostId, UUID renterId, String reason, AuditTrail.Actor actor) {
        if (reason.isBlank()) {
            throw new Refused("a reason is required");
        }
        transactions.executeWithoutResult(status -> {
            int marked = jdbc.sql("""
                            update hosts.hosts h set test_renter_id = :renterId, updated_at = :now, version = version + 1
                            where h.id = :hostId and h.status = 'pending' and h.last_seen_at is null
                              and not exists (select 1 from hosts.host_gpus g where g.host_id = h.id)
                            """)
                    .param("renterId", renterId)
                    .param("now", Timestamp.from(Instant.now(clock)))
                    .param("hostId", hostId)
                    .update();
            if (marked == 0) {
                throw new Refused("there is no host " + hostId + " that's new and has never connected");
            }
            audit.record(new AuditTrail.Entry(
                    actor,
                    "host.test-machine",
                    "host",
                    hostId.toString(),
                    reason,
                    Map.of(),
                    Map.of("testRenter", renterId.toString())));
        });
    }

    private Change change(UUID hostId, HostStatus to, String reason, AuditTrail.Actor actor) {
        if (reason == null || reason.isBlank()) {
            throw new Refused("a reason is required");
        }
        return Objects.requireNonNull(transactions.execute(status -> {
            var from = jdbc.sql("select status from hosts.hosts where id = :hostId for update")
                    .param("hostId", hostId)
                    .query(String.class)
                    .optional()
                    .orElseThrow(() -> new Refused("there is no host " + hostId));
            if (from.equals(HostStatus.REMOVED.dbValue())) {
                throw new Refused("host " + hostId + " was removed by its owner and never comes back");
            }
            if (from.equals(to.dbValue())) {
                return new Change(hostId, from, from, false);
            }
            var now = Instant.now(clock);
            if (to == HostStatus.ACTIVE) {
                requireReadyToActivate(hostId, now);
            }
            jdbc.sql("update hosts.hosts set status = :to, updated_at = :now, version = version + 1 where id = :hostId")
                    .param("to", to.dbValue())
                    .param("now", Timestamp.from(now))
                    .param("hostId", hostId)
                    .update();
            jdbc.sql("""
                            insert into hosts.status_changes (id, host_id, from_status, to_status, reason, changed_by, created_at)
                            values (:id, :hostId, :from, :to, :reason, :by, :now)
                            """)
                    .param("id", ids.newId())
                    .param("hostId", hostId)
                    .param("from", from)
                    .param("to", to.dbValue())
                    .param("reason", reason.strip())
                    .param("by", actor.label())
                    .param("now", Timestamp.from(now))
                    .update();
            audit.record(new AuditTrail.Entry(
                    actor,
                    to == HostStatus.ACTIVE ? "host.activate" : "host.suspend",
                    "host",
                    hostId.toString(),
                    reason,
                    Map.of("status", from),
                    Map.of("status", to.dbValue())));
            events.publishEvent(new HostStandingChanged(hostId));
            return new Change(hostId, from, to.dbValue(), true);
        }));
    }

    private void requireReadyToActivate(UUID hostId, Instant now) {
        boolean certificate = jdbc.sql("""
                        select exists (select 1 from hosts.host_certificates
                                       where host_id = :hostId and revoked_at is null and not_after > :now)
                        """)
                .param("hostId", hostId)
                .param("now", Timestamp.from(now))
                .query(Boolean.class)
                .single();
        if (!certificate) {
            throw new Refused("host " + hostId + " has no valid certificate: enrol its agent first");
        }
        boolean listing = jdbc.sql("select exists (select 1 from hosts.price_listings where host_id = :hostId)")
                .param("hostId", hostId)
                .query(Boolean.class)
                .single();
        if (!listing) {
            throw new Refused("host " + hostId + " has no listing: its owner sets one with PUT /v1/hosts/{id}/listing");
        }
        boolean gpu = jdbc.sql(
                        "select exists (select 1 from hosts.host_gpus where host_id = :hostId and gone_at is null)")
                .param("hostId", hostId)
                .query(Boolean.class)
                .single();
        if (!gpu) {
            throw new Refused("host " + hostId + " has no reported GPU: its agent must connect first");
        }
    }
}
