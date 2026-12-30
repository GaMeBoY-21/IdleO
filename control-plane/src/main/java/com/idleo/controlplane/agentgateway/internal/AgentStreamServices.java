package com.idleo.controlplane.agentgateway.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.agentgateway.ImagesToPrefetch;
import com.idleo.controlplane.agentgateway.OfferReplies;
import com.idleo.controlplane.agentgateway.SessionCredentials;
import com.idleo.controlplane.agentgateway.SessionLogProgress;
import com.idleo.controlplane.agentgateway.SessionReconciliation;
import com.idleo.controlplane.agentgateway.SessionSignals;
import com.idleo.controlplane.agentgateway.SessionStartProgress;
import com.idleo.controlplane.agentgateway.SessionStatuses;
import com.idleo.controlplane.agentgateway.UsageReports;
import com.idleo.controlplane.hosts.AgentVersions;
import com.idleo.controlplane.hosts.HostAgentReports;
import com.idleo.controlplane.hosts.HostAgentRequests;
import com.idleo.controlplane.hosts.HostListings;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Everything an {@link AgentStream} works with, in one place. */
@Component
class AgentStreamServices implements DisposableBean {

    private final HostAgentReports reports;
    private final HostAgentRequests hostRequests;
    private final HostStatusSender hostStatus;
    private final HostListings listings;
    private final AgentCommandService commands;
    private final ObjectProvider<OfferReplies> offerReplies;
    private final ObjectProvider<SessionStatuses> sessionStatuses;
    private final ObjectProvider<SessionLogProgress> logProgress;
    private final ObjectProvider<SessionStartProgress> startProgress;
    private final ObjectProvider<SessionReconciliation> reconciliation;
    private final ObjectProvider<SessionCredentials> credentials;
    private final ObjectProvider<UsageReports> usageReports;
    private final ObjectProvider<SessionSignals> signals;
    private final ObjectProvider<ImagesToPrefetch> prefetch;
    private final ObjectProvider<CommandDelivery> delivery;
    private final Presence presence;
    private final TelemetryRing telemetry;
    private final ConnectedAgents connected;
    private final ConnectQueue queue;
    private final AgentGatewayMetrics metrics;
    private final AgentGatewayProperties properties;
    private final AgentVersions versions;
    private final IdGenerator ids;
    private final InstanceId instanceId;
    private final JsonMapper json;
    private final Clock clock;
    private final HealthDays days;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        var thread = new Thread(runnable, "agent-hello-timer");
        thread.setDaemon(true);
        return thread;
    });

    AgentStreamServices(
            HostAgentReports reports,
            HostAgentRequests hostRequests,
            HostStatusSender hostStatus,
            HostListings listings,
            AgentCommandService commands,
            ObjectProvider<OfferReplies> offerReplies,
            ObjectProvider<SessionStatuses> sessionStatuses,
            ObjectProvider<SessionLogProgress> logProgress,
            ObjectProvider<SessionStartProgress> startProgress,
            ObjectProvider<SessionReconciliation> reconciliation,
            ObjectProvider<SessionCredentials> credentials,
            ObjectProvider<UsageReports> usageReports,
            ObjectProvider<SessionSignals> signals,
            ObjectProvider<ImagesToPrefetch> prefetch,
            ObjectProvider<CommandDelivery> delivery,
            Presence presence,
            TelemetryRing telemetry,
            ConnectedAgents connected,
            ConnectQueue queue,
            AgentGatewayMetrics metrics,
            AgentGatewayProperties properties,
            AgentVersions versions,
            IdGenerator ids,
            InstanceId instanceId,
            JsonMapper json,
            Clock clock,
            HealthDays days) {
        this.days = days;
        this.reports = reports;
        this.hostRequests = hostRequests;
        this.hostStatus = hostStatus;
        this.listings = listings;
        this.commands = commands;
        this.offerReplies = offerReplies;
        this.sessionStatuses = sessionStatuses;
        this.logProgress = logProgress;
        this.startProgress = startProgress;
        this.reconciliation = reconciliation;
        this.credentials = credentials;
        this.usageReports = usageReports;
        this.signals = signals;
        this.prefetch = prefetch;
        this.delivery = delivery;
        this.presence = presence;
        this.telemetry = telemetry;
        this.connected = connected;
        this.queue = queue;
        this.metrics = metrics;
        this.properties = properties;
        this.versions = versions;
        this.ids = ids;
        this.instanceId = instanceId;
        this.json = json;
        this.clock = clock;
    }

    HostAgentReports reports() {
        return reports;
    }

    HostListings listings() {
        return listings;
    }

    HostAgentRequests hostRequests() {
        return hostRequests;
    }

    HostStatusSender hostStatus() {
        return hostStatus;
    }

    AgentCommandService commands() {
        return commands;
    }

    /** The images worth having before a job needs them; none if the sessions module isn't there. */
    java.util.List<ImagesToPrefetch.Image> prefetchImages() {
        var port = prefetch.getIfAvailable();
        return port == null ? java.util.List.of() : port.images();
    }

    @Nullable
    OfferReplies offerReplies() {
        return offerReplies.getIfAvailable();
    }

    @Nullable
    SessionLogProgress logProgress() {
        return logProgress.getIfAvailable();
    }

    @Nullable
    SessionStartProgress startProgress() {
        return startProgress.getIfAvailable();
    }

    @Nullable
    SessionStatuses sessionStatuses() {
        return sessionStatuses.getIfAvailable();
    }

    @Nullable
    SessionReconciliation reconciliation() {
        return reconciliation.getIfAvailable();
    }

    @Nullable
    SessionCredentials credentials() {
        return credentials.getIfAvailable();
    }

    @Nullable
    UsageReports usageReports() {
        return usageReports.getIfAvailable();
    }

    @Nullable
    SessionSignals signals() {
        return signals.getIfAvailable();
    }

    @Nullable
    CommandDelivery delivery() {
        return delivery.getIfAvailable();
    }

    Presence presence() {
        return presence;
    }

    TelemetryRing telemetry() {
        return telemetry;
    }

    ConnectQueue queue() {
        return queue;
    }

    ConnectedAgents connected() {
        return connected;
    }

    AgentGatewayMetrics metrics() {
        return metrics;
    }

    AgentGatewayProperties properties() {
        return properties;
    }

    AgentVersions versions() {
        return versions;
    }

    IdGenerator ids() {
        return ids;
    }

    InstanceId instanceId() {
        return instanceId;
    }

    JsonMapper json() {
        return json;
    }

    HealthDays days() {
        return days;
    }

    Clock clock() {
        return clock;
    }

    ScheduledExecutorService scheduler() {
        return scheduler;
    }

    @Override
    public void destroy() {
        scheduler.shutdownNow();
    }
}
