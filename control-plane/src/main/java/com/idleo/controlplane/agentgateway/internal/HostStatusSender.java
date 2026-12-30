package com.idleo.controlplane.agentgateway.internal;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import com.idleo.controlplane.agentgateway.AgentCommands;
import com.idleo.controlplane.agentgateway.HostUpdateNeeded;
import com.idleo.controlplane.billing.HostEarnings;
import com.idleo.controlplane.billing.HostEarningsChanged;
import com.idleo.controlplane.hosts.AgentReleaseCached;
import com.idleo.controlplane.hosts.AgentReleases;
import com.idleo.controlplane.hosts.AgentVersions;
import com.idleo.controlplane.hosts.AgentVersionsChanged;
import com.idleo.controlplane.hosts.BlocklistCached;
import com.idleo.controlplane.hosts.Blocklists;
import com.idleo.controlplane.hosts.HostAgentRequests;
import com.idleo.controlplane.hosts.HostMinimums;
import com.idleo.controlplane.hosts.HostMinimumsCached;
import com.idleo.controlplane.hosts.HostStandingChanged;
import com.idleo.controlplane.hosts.HostWork;
import gpu.agent.v1.AgentGateway.OpenStreamResponse;
import gpu.agent.v1.AgentGateway.UpdateAgent;
import gpu.agent.v1.AgentGateway.UpdateBlocklist;
import gpu.agent.v1.AgentGateway.UpdateHostMinimums;
import gpu.agent.v1.Host.HostState;
import gpu.agent.v1.Host.HostStatus;
import gpu.agent.v1.Host.PayoutSent;
import gpu.agent.v1.Host.RecentJob;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the control plane tells a host's agent about itself (ADR 0034), both through the durable command queue, each
 * replacing the last undelivered one:
 *
 * <ul>
 *   <li>{@code HostStatus}, for its tray: after Welcome, whenever the host's status or pause changes ({@link
 *       HostStandingChanged}), and whenever its earnings change ({@link HostEarningsChanged}); today's earnings are
 *       billing's own figure, from the ledger.
 *   <li>{@code UpdateAgent}, once per connection after Welcome and whenever this instance caches a newer release
 *       ({@link AgentReleaseCached}), only when the hosts module says the host should have it.
 *   <li>{@code UpdateBlocklist} (ADR 0038) and {@code UpdateHostMinimums} (ADR 0092), on the same terms: only when the agent
 *       holds an older list.
 * </ul>
 */
@Component
class HostStatusSender {

    private static final Logger log = LoggerFactory.getLogger(HostStatusSender.class);
    static final String HOST_STATUS = "host_status";
    static final String UPDATE_AGENT = "update_agent";
    static final String UPDATE_BLOCKLIST = "update_blocklist";
    static final String UPDATE_HOST_MINIMUMS = "update_host_minimums";
    /** How many finished jobs the IdleO window's Earnings tab lists. */
    static final int RECENT_JOBS = 5;

    private final HostAgentRequests hosts;
    private final HostEarnings earnings;
    private final HostWork work;
    private final AgentReleases releases;
    private final Blocklists blocklists;
    private final HostMinimums minimums;
    private final AgentCommands commands;
    private final ConnectedAgents connected;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;
    private final AgentVersions versions;

    HostStatusSender(
            HostAgentRequests hosts,
            HostEarnings earnings,
            HostWork work,
            AgentReleases releases,
            Blocklists blocklists,
            HostMinimums minimums,
            AgentCommands commands,
            ConnectedAgents connected,
            PlatformTransactionManager transactionManager,
            ApplicationEventPublisher events,
            AgentVersions versions) {
        this.events = events;
        this.versions = versions;
        this.hosts = hosts;
        this.earnings = earnings;
        this.work = work;
        this.releases = releases;
        this.blocklists = blocklists;
        this.minimums = minimums;
        this.commands = commands;
        this.connected = connected;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** Right after Welcome, before anything queued is delivered: where the host stands, and any update for it. */
    void welcomed(UUID hostId, String agentVersion, AgentStream.HeldLists held) {
        transactions.executeWithoutResult(status -> {
            queueStatus(hostId);
            tell(hostId, agentVersion, queueUpdate(hostId, agentVersion));
            queueBlocklist(hostId, held.blocklist());
            queueMinimums(hostId, held.minimums());
        });
    }

    /** Tells the owner when the host takes no jobs: always for a blocked version, else when no update is coming. */
    private void tell(UUID hostId, String agentVersion, boolean updating) {
        var standing = versions.of(agentVersion);
        if (standing.state() == AgentVersions.State.BLOCKED || !standing.state().takesJobs() && !updating) {
            events.publishEvent(new HostUpdateNeeded(
                    hostId, agentVersion, standing.state().name().toLowerCase(Locale.ROOT), standing.notice()));
        }
    }

    /** A version was marked or unmarked (ADR 0094): the laptops connected here hear where they stand now. */
    @EventListener
    void on(AgentVersionsChanged event) {
        // Once it is committed, so what's read is what was marked.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (var hostId : connected.hostIds()) {
                    var stream = connected.get(hostId);
                    if (stream == null) {
                        continue;
                    }
                    try {
                        transactions.executeWithoutResult(status -> {
                            queueStatus(hostId);
                            boolean updating = queueUpdate(hostId, stream.agentVersion());
                            if (stream.agentVersion().equals(event.version())) {
                                tell(hostId, stream.agentVersion(), updating);
                            }
                        });
                    } catch (RuntimeException e) {
                        log.warn("Couldn't tell host {} where version {} stands", hostId, event.version(), e);
                    }
                }
            }
        });
    }

    /** The host rolled a version back: an update it hasn't received yet isn't sent any more. */
    void rolledBack(UUID hostId, String agentVersion) {
        transactions.executeWithoutResult(status -> queueUpdate(hostId, agentVersion));
    }

    /** Where the host stands now, queued for its agent. */
    void sendStatus(UUID hostId) {
        transactions.executeWithoutResult(status -> queueStatus(hostId));
    }

    private static Timestamp timestamp(Instant at) {
        return Timestamp.newBuilder()
                .setSeconds(at.getEpochSecond())
                .setNanos(at.getNano())
                .build();
    }

    @ApplicationModuleListener
    void on(HostStandingChanged event) {
        queueStatus(event.hostId());
    }

    @ApplicationModuleListener
    void on(HostEarningsChanged event) {
        event.hostIds().forEach(this::queueStatus);
    }

    /** A new manifest on this instance: offered to (or withdrawn from) the agents whose streams it holds. */
    @EventListener
    void on(AgentReleaseCached event) {
        for (var hostId : connected.hostIds()) {
            var stream = connected.get(hostId);
            if (stream == null) {
                continue;
            }
            try {
                transactions.executeWithoutResult(status -> queueUpdate(hostId, stream.agentVersion()));
            } catch (RuntimeException e) {
                log.warn("Couldn't offer release {} to host {}; its next connection will", event.version(), hostId, e);
            }
        }
    }

    /** A newer abuse blocklist on this instance (ADR 0038): sent to the agents whose streams it holds and whose runner has an older one. */
    @EventListener
    void on(BlocklistCached event) {
        toConnected("abuse blocklist " + event.version(), (hostId, held) -> queueBlocklist(hostId, held.blocklist()));
    }

    /** Newer minimums on this instance (ADR 0092): sent to the agents whose streams it holds and who hold older ones. */
    @EventListener
    void on(HostMinimumsCached event) {
        toConnected("host minimums " + event.version(), (hostId, held) -> queueMinimums(hostId, held.minimums()));
    }

    private void toConnected(String what, BiConsumer<UUID, AgentStream.HeldLists> queue) {
        for (var hostId : connected.hostIds()) {
            var stream = connected.get(hostId);
            if (stream == null) {
                continue;
            }
            try {
                transactions.executeWithoutResult(status -> queue.accept(hostId, stream.heldLists()));
            } catch (RuntimeException e) {
                log.warn("Couldn't send {} to host {}; its next connection will", what, hostId, e);
            }
        }
    }

    /**
     * Queues the list the host's runner doesn't have yet, in place of any earlier one, or withdraws one it no longer
     * needs. The agent acks it, and uses it only if its signature verifies against the release key built into it.
     */
    private void queueBlocklist(UUID hostId, String held) {
        var newer = blocklists.newerThan(held);
        if (newer.isEmpty()) {
            commands.withdrawFor(hostId, UPDATE_BLOCKLIST);
            return;
        }
        var update = newer.get();
        commands.replace(
                hostId,
                UPDATE_BLOCKLIST,
                OpenStreamResponse.newBuilder()
                        .setUpdateBlocklist(UpdateBlocklist.newBuilder()
                                .setVersion(update.version())
                                .setBlocklist(ByteString.copyFrom(update.blocklist()))
                                .setSignature(ByteString.copyFrom(update.signature()))));
    }

    /** The minimums the host doesn't hold itself to yet, on {@link #queueBlocklist}'s terms. */
    private void queueMinimums(UUID hostId, String held) {
        var newer = minimums.newerMinimums(held);
        if (newer.isEmpty()) {
            commands.withdrawFor(hostId, UPDATE_HOST_MINIMUMS);
            return;
        }
        var update = newer.get();
        commands.replace(
                hostId,
                UPDATE_HOST_MINIMUMS,
                OpenStreamResponse.newBuilder()
                        .setUpdateHostMinimums(UpdateHostMinimums.newBuilder()
                                .setVersion(update.version())
                                .setMinimums(ByteString.copyFrom(update.minimums()))
                                .setSignature(ByteString.copyFrom(update.signature()))));
    }

    private void queueStatus(UUID hostId) {
        var standing = hosts.standing(hostId);
        if (standing.isEmpty()) {
            return;
        }
        var earned = earnings.earnedLately(hostId);
        var message = HostStatus.newBuilder()
                .setState(state(standing.get().state()))
                .setEarnedTodayPaise(earned.today())
                .setEarnedWeekPaise(earned.week())
                .setEarnedMonthPaise(earned.month())
                .setCurrency(earnings.currencyOf(hostId));
        // The last few jobs: how long each ran and what it paid the host, nothing of the renter's.
        var finished = work.recent(hostId, RECENT_JOBS);
        var paid = earnings.bySession(
                hostId,
                finished.stream().map(HostWork.FinishedSession::sessionId).toList());
        for (var job : finished) {
            message.addRecentJobs(RecentJob.newBuilder()
                    .setEndedAt(Timestamp.newBuilder()
                            .setSeconds(job.endedAt().getEpochSecond())
                            .setNanos(job.endedAt().getNano()))
                    .setSeconds((int) Math.min(job.seconds(), Integer.MAX_VALUE))
                    .setEarnedPaise(paid.getOrDefault(job.sessionId(), HostEarnings.Earned.NONE)
                            .netPaise()));
        }
        earnings.nextPayoutOn(hostId).ifPresent(date -> message.setNextPayoutOn(date.toString()));
        earnings.lastPayout(hostId)
                .ifPresent(payout -> message.setLastPayout(PayoutSent.newBuilder()
                        .setSentAt(Timestamp.newBuilder()
                                .setSeconds(payout.sentAt().getEpochSecond())
                                .setNanos(payout.sentAt().getNano()))
                        .setAmountPaise(payout.amountPaise())));
        var running = work.current(List.of(hostId)).get(hostId);
        if (running != null) {
            message.setEarningNowPaise(running.earnedSoFarPaise());
        }
        var until = standing.get().pausedUntil();
        if (until != null) {
            message.setPausedUntil(timestamp(until));
        }
        // Always said, so a stop turned off on the website reaches the laptop too (ADR 0107).
        message.setEmergencyStopped(standing.get().emergencyStopped());
        var maintenanceFrom = standing.get().maintenanceFrom();
        if (maintenanceFrom != null) {
            message.setMaintenanceFrom(timestamp(maintenanceFrom));
        }
        var maintenanceUntil = standing.get().maintenanceUntil();
        if (maintenanceUntil != null) {
            message.setMaintenanceUntil(timestamp(maintenanceUntil));
        }
        var health = standing.get().healthNote();
        if (health != null) {
            message.setHealthNote(health);
        }
        versions.ofHost(hostId).map(AgentVersions.Standing::notice).ifPresent(message::setUpdateNotice);
        commands.replace(hostId, HOST_STATUS, OpenStreamResponse.newBuilder().setHostStatus(message));
    }

    /**
     * Queues the update the host should have, in place of any earlier one, or withdraws an undelivered one it should no
     * longer get (its rollout lowered to stop a release, or rolled back there). Whether there is one.
     */
    boolean queueUpdate(UUID hostId, String agentVersion) {
        var offered = releases.updateFor(hostId, agentVersion);
        if (offered.isEmpty()) {
            commands.withdrawFor(hostId, UPDATE_AGENT);
        }
        offered.ifPresent(update -> commands.replace(
                hostId,
                UPDATE_AGENT,
                OpenStreamResponse.newBuilder()
                        .setUpdateAgent(UpdateAgent.newBuilder()
                                .setVersion(update.version())
                                .setManifest(ByteString.copyFrom(update.manifest()))
                                .setManifestSignature(ByteString.copyFrom(update.signature()))
                                .setAppUrl(update.appUrl())
                                .setDistroUrl(update.distroUrl()))));
        return offered.isPresent();
    }

    static HostState state(String standing) {
        return switch (standing) {
            case "pending" -> HostState.HOST_STATE_PENDING_APPROVAL;
            case "active" -> HostState.HOST_STATE_ACTIVE;
            case "paused" -> HostState.HOST_STATE_PAUSED;
            case "removed" -> HostState.HOST_STATE_REMOVED;
            case "suspended" -> HostState.HOST_STATE_SUSPENDED;
            default -> throw new IllegalArgumentException("unknown host standing " + standing);
        };
    }
}
