package com.idleo.controlplane;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

/**
 * Refuses to start the prod profile with a development setting (ADR 0013). Development-only behaviour is
 * always a setting, never a code path, and every such setting is checked here:
 *
 * <ul>
 *   <li>{@code agentgateway.allow-development-hosts}, which lets a Mac or fake GPUs connect;
 *   <li>a trusted identity issuer that is plain HTTP or on this machine, like the local sign-in server;
 *   <li>{@code sessions.storage.provider: minio}, the local object storage (ADR 0016);
 *   <li>a {@code sessions.templates.catalog} other than the bundled one, such as templates/development.yaml
 *       for the agent's development runner (ADR 0016);
 *   <li>a web origin in {@code web.allowed-origins} that is {@code *}, plain HTTP or on this machine (ADR 0018);
 *   <li>an {@code identity.web-app-url}, where CLI sign-ins are approved, that is plain HTTP or on this machine
 *       (ADR 0025);
 *   <li>a {@code hosts.link.web-app-url}, where a host link is approved, that is plain HTTP or on this machine (ADR 0032);
 *   <li>a {@code notifications.web-app-url}, {@code notifications.host-site-url} or {@code
 *       notifications.admin-site-url}, where an email's links go (the renter app's, the host site's and the admin
 *       site's, ADR 0058), that is plain HTTP or on this machine; a
 *       {@code notifications.email.from} on this machine; a mail server ({@code spring.mail.host}) on this machine,
 *       such as the local mail catcher; or an email provider other than {@code smtp} (ADR 0026); a sender that isn't on
 *       the web app's domain, no SMTP credentials, or no signing secret for the provider's webhook (ADR 0036);
 *   <li>{@code springdoc.api-docs.enabled}: the API contract is generated in tests and committed, never served
 *       (ADR 0018);
 *   <li>no {@code identity.invite-code-key}, the HMAC key for invite and recovery codes (ADR 0024), or either it or
 *       {@code identity.admin.totp-key} set to the tests' committed value (application-test.yaml, which ships in the
 *       jar and is read from there, so the values are never copied);
 *   <li>no {@code messaging.seal-key}, the key every message body is sealed under, or the tests' (ADR 0079);
 *   <li>{@code sessions.secrets.seal-key}, the key renters' secrets are sealed under, set to the tests' (ADR 0088);
 *   <li>{@code identity.invite-only} false, which lets anyone in without a code (ADR 0024);
 *   <li>no grievance officer ({@code legal.grievance.*}), or development's placeholder (ADR 0037);
 *   <li>no {@code identity.provider-admin.credentials}, the sign-in provider's service account that erasing an account
 *       deletes its sign-in identity with (ADR 0037);
 *   <li>a renter limit above production's ({@link #PRODUCTION_LIMITS}, ADR 0025), as the end-to-end harness and the
 *       tests lift them;
 *   <li>no OTLP endpoint for metrics, traces or logs, one that is plain HTTP or on this machine, or any of the three
 *       exports turned off ({@link #OTLP_ENDPOINTS}, ADR 0036);
 *   <li>backups held by anything but CloudNativePG ({@code backups.held-by}): WAL-G and the control plane's watch of its
 *       bucket are ./start.sh's, and in the cluster that watch would read a layout CloudNativePG doesn't write and page
 *       for a backup that happened; or {@code backups.create-bucket}, development's (ADR 0036, 0047). No
 *       {@code backups.storage.*} is needed: CloudNativePG reports its own backups;
 *   <li>a passkey relying party ({@code identity.admin.passkeys.rp-id}) on this machine, where no passkey made for the
 *       real web app would work (ADR 0051); no admin site ({@code web.admin-origins}), or one that is plain HTTP, on this
 *       machine, or off the passkeys' domain (ADR 0058);
 *   <li>a cooling-off delay shorter, or a refund limit higher, than the approval engine's own (ADR 0051);
 *   <li>more free credit given by one admin without another's approval than ₹1,000 at once and ₹5,000 a day (ADR 0083);
 *   <li>a dispute window, a UPI-change hold or a lease shorter than production's own ({@link #PRODUCTION_FLOORS});
 *   <li>{@code console.seed.allowed}, which lets {@code seed-console} make up 100,000 people (ADR 0052);
 *   <li>{@code e2e.clock-file}, which lets a file move the whole control plane's time (ADR 0057);
 *   <li>no address for a sanctions list ({@code markets.sanctions.*-url}), as a local stack reads none: payees would be
 *       screened against nothing, and no match would ever hold a payout (ADR 0066);
 *   <li>no off-site store for the audit log ({@code identity.audit.offsite.*}), or one that is plain HTTP or on this
 *       machine (ADR 0051);
 *   <li>Razorpay's test keys, an API other than Razorpay's (the fake), live keys without a webhook secret or without
 *       the GSTIN, legal name and address invoices carry, or TCS on (ADR 0039); and live keys anywhere but prod;
 *   <li>any Stripe key, as only its test mode is built (ADR 0066), an API other than Stripe's, or a {@code
 *       billing.web-app-url} that is plain HTTP or on this machine; and Stripe's live keys in every profile;
 *   <li>RazorpayX's test keys, an API other than Razorpay's, keys without a webhook secret or account number, live keys
 *       before the CA has confirmed the TDS settings ({@code legal.tds.confirmed}), no PAN key or the tests' one, or the
 *       fake PAN check (ADR 0040); and RazorpayX's live keys anywhere but prod;
 *   <li>an {@code images.platform} other than linux/amd64, any {@code images.dev-registries}, or no scanner token or
 *       registry-token key, or the tests' (ADR 0042);
 *   <li>{@code server.forward-headers-strategy} on without {@code server.tomcat.remoteip.internal-proxies}, the
 *       ingress's own addresses: Tomcat's default believes X-Forwarded-For from every private address, so anything
 *       inside the network could pick the address a request is counted under (ADR 0045);
 *   <li>{@code web.faults.server-error-percent} above 0, which fails that share of API calls on purpose, for the
 *       proof that a broken canary is rolled back (ServerErrorFaults, ADR 0046);
 *   <li>the {@code real} profile, a local stack on the real services' free plans, or either of its limits ({@link
 *       #FREE_TIER_LIMITS}); and, anywhere but prod, a real bucket or Resend without its limit
 *       (docs/runbooks/real-services.md).
 * </ul>
 *
 * <p>It runs before any other bean is created, so nothing starts with such a setting, not even briefly.
 */
@Component
class ProductionSettingsGuard implements BeanFactoryPostProcessor {

    private static final List<String> LOCAL_HOSTS = List.of("localhost", "127.0.0.1", "[::1]", "::1");
    static final String BUNDLED_CATALOG = "classpath:templates/catalog.yaml";

    /**
     * Production's renter limits, as application.yaml sets them (a test keeps the two equal). The prod profile may
     * tighten one; lifting one is the harness's setting, never production's.
     */
    static final Map<String, Integer> PRODUCTION_LIMITS = Map.ofEntries(
            Map.entry("limits.requests-per-minute", 60),
            Map.entry("limits.log-reads-per-minute", 120),
            Map.entry("limits.cli-logins-per-hour", 10),
            Map.entry("limits.host-links-per-hour", 10),
            Map.entry("limits.vitals-per-minute", 30),
            Map.entry("limits.support-messages-per-hour", 5),
            Map.entry("limits.phone-codes-per-number-per-hour", 3),
            Map.entry("limits.phone-codes-per-device-per-hour", 5),
            Map.entry("limits.phone-codes-per-address-per-hour", 10),
            Map.entry("limits.phone-codes-per-day", 200),
            Map.entry("limits.email-codes-per-email-per-hour", 5),
            Map.entry("limits.email-codes-per-device-per-hour", 10),
            Map.entry("limits.email-codes-per-address-per-hour", 10),
            Map.entry("limits.email-codes-per-day", 60),
            Map.entry("sessions.limits.new-per-hour", 10),
            Map.entry("sessions.limits.new-per-hour-first-day", 2),
            Map.entry("sessions.limits.at-once", 3));

    /**
     * Where metrics, traces and logs go (ADR 0036), each with the switch that turns its export off: production sends
     * all three, over HTTPS, to an endpoint that isn't this machine.
     */
    static final Map<String, String> OTLP_ENDPOINTS = new TreeMap<>(Map.of(
            "management.otlp.metrics.export.url", "management.otlp.metrics.export.enabled",
            "management.opentelemetry.tracing.export.otlp.endpoint", "management.tracing.export.otlp.enabled",
            "management.opentelemetry.logging.export.otlp.endpoint", "management.logging.export.otlp.enabled"));

    /**
     * What no production setting may be made shorter than, each today's production value and why:
     *
     * <ul>
     *   <li>{@code legal.payouts.dispute-window}, 7 days: a session's earnings wait this long before a payout takes them,
     *       so a renter's report, which may come up to 7 days after the session (ADR 0028), still reaches money that's
     *       there to give back (ADR 0040). Shorter pays hosts what a report may yet take back.
     *   <li>{@code payouts.change-hold}, 48 hours: a changed UPI ID holds payouts this long, and the owner is told at once,
     *       so a stolen sign-in that changes where payouts go is stopped before anything is paid there (ADR 0040).
     *   <li>{@code sessions.leases.ttl}, 2 minutes: a batch session's lease (rule 2, ADR 0016), renewed every 30 seconds.
     *       Shorter, one late renewal on home internet ends a session that's running fine, and the renter's work with it.
     *   <li>{@code identity.email-codes.again-after}, 30 seconds: between two sign-in codes to one email (ADR 0084). Shorter,
     *       one script fills someone's mailbox and spends the day's codes.
     * </ul>
     */
    static final Map<String, Duration> PRODUCTION_FLOORS = new TreeMap<>(Map.of(
            "identity.email-codes.again-after", Duration.ofSeconds(30),
            "legal.payouts.dispute-window", Duration.ofDays(7),
            "payouts.change-hold", Duration.ofHours(48),
            "sessions.leases.ttl", Duration.ofMinutes(2)));

    /** The sanctions lists payees are screened against (ADR 0066), each read from its publisher. */
    private static final List<String> SANCTIONS_LISTS =
            List.of("markets.sanctions.ofac-url", "markets.sanctions.un-url", "markets.sanctions.eu-url");

    /** What the approval engine may not be made weaker than (ADR 0051). */
    private static final Duration MIN_COOLING_MONEY = Duration.ofHours(1);

    private static final Duration MIN_COOLING_ACCESS = Duration.ofHours(24);
    private static final long MAX_REFUND_LIMIT = 200_000;
    private static final long MAX_CREDIT_AT_ONCE = 100_000;
    private static final long MAX_CREDIT_AT_ONCE_A_DAY = 500_000;

    /** The audit log's off-site store (ADR 0051), besides the endpoint: all needed to write to it. */
    static final List<String> AUDIT_OFFSITE_SETTINGS = List.of(
            "identity.audit.offsite.bucket",
            "identity.audit.offsite.access-key-id",
            "identity.audit.offsite.secret-access-key");

    /** The keys whose committed test values production must never use. */
    static final List<String> SECRET_KEYS = List.of(
            "identity.admin.totp-key",
            "identity.invite-code-key",
            "notifications.email.webhook-secret",
            "payouts.pan.key",
            "billing.payer-hash.pepper",
            "images.scanner.token",
            "images.registry-token.key",
            "messaging.seal-key",
            "sessions.secrets.seal-key");

    /** A development stack's limits on a real service's free plan, each with the setting that names the service's host. */
    static final Map<String, String> FREE_TIER_LIMITS = new TreeMap<>(Map.of(
            "sessions.storage.free-tier.max-stored", "sessions.storage.endpoint",
            "notifications.email.free-tier.per-day", "spring.mail.host"));

    private static final List<String> FREE_PLAN_HOSTS = List.of("r2.cloudflarestorage.com", "resend.com");

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        var environment = beanFactory.getBean(Environment.class);
        // Stripe is test mode only until its live mode is built and reviewed (ADR 0066): no profile may hold a live
        // key.
        if (stripeKey(Binder.get(environment)).matches("(sk|rk)_live_.*")) {
            throw new IllegalStateException("Refusing to start with Stripe's live keys: only its test mode is built");
        }
        if (!environment.matchesProfiles("prod")) {
            // Live keys take real money: only production may hold them (ADR 0039).
            if (Binder.get(environment)
                    .bind("billing.razorpay.key-id", String.class)
                    .orElse("")
                    .strip()
                    .startsWith("rzp_live_")) {
                throw new IllegalStateException("Refusing to start with Razorpay's live keys outside the prod profile");
            }
            // Live RazorpayX keys move real money out: only production may hold them (ADR 0040).
            if (Binder.get(environment)
                    .bind("payouts.razorpayx.key-id", String.class)
                    .orElse("")
                    .strip()
                    .startsWith("rzp_live_")) {
                throw new IllegalStateException(
                        "Refusing to start with RazorpayX's live keys outside the prod profile");
            }
            // A development stack on a real service costs money past its free plan: never without the limit that keeps
            // it inside.
            FREE_TIER_LIMITS.forEach((limit, host) -> {
                var service = Binder.get(environment).bind(host, String.class).orElse("");
                if (FREE_PLAN_HOSTS.stream().anyMatch(service.toLowerCase(Locale.ROOT)::contains)
                        && !Binder.get(environment).bind(limit, String.class).isBound()) {
                    throw new IllegalStateException("Refusing to start with a real " + host + " and no " + limit
                            + " outside the prod profile: start it with ./start.sh --real");
                }
            });
            return;
        }
        var problems = problems(environment);
        if (!problems.isEmpty()) {
            throw new IllegalStateException(
                    "Refusing to start the prod profile with development settings: " + String.join("; ", problems));
        }
    }

    record IssuerUri(String issuerUri) {}

    /** Every development setting in this environment, whatever its profile. */
    static List<String> problems(Environment environment) {
        var problems = new ArrayList<String>();
        var binder = Binder.get(environment);
        if (binder.bind("agentgateway.allow-development-hosts", Boolean.class).orElse(false)) {
            problems.add("agentgateway.allow-development-hosts is true");
        }
        if ("minio"
                .equalsIgnoreCase(
                        binder.bind("sessions.storage.provider", String.class).orElse(""))) {
            problems.add("sessions.storage.provider is minio");
        }
        var catalog = binder.bind("sessions.templates.catalog", String.class).orElse(BUNDLED_CATALOG);
        if (!BUNDLED_CATALOG.equals(catalog.strip())) {
            problems.add("sessions.templates.catalog is " + catalog + ", not the bundled catalog");
        }
        for (var origin : binder.bind("web.allowed-origins", Bindable.listOf(String.class))
                .orElse(List.of())) {
            if (isDevelopmentOrigin(origin)) {
                problems.add("web origin " + origin.strip() + " is *, plain HTTP or on this machine");
            }
        }
        if (binder.bind("springdoc.api-docs.enabled", Boolean.class).orElse(false)) {
            problems.add("springdoc.api-docs.enabled is true");
        }
        for (var issuer : binder.bind("identity.issuers", Bindable.listOf(IssuerUri.class))
                .orElse(List.of())) {
            if (isDevelopmentIssuer(issuer.issuerUri())) {
                problems.add("identity issuer " + issuer.issuerUri() + " is plain HTTP or on this machine");
            }
        }
        // The grievance officer the pages name (ADR 0037): a real one, never development's placeholder.
        for (var field : List.of("legal.grievance.name", "legal.grievance.email", "legal.grievance.postal-address")) {
            var value = binder.bind(field, String.class).orElse("").toLowerCase(Locale.ROOT);
            if (value.isBlank() || value.contains("example.invalid") || value.contains("development")) {
                problems.add(field + " is missing or development's placeholder");
            }
        }
        // Erasing an account deletes it at the sign-in provider too (ADR 0037): never without the means to.
        if (binder.bind("identity.provider-admin.credentials", String.class)
                .orElse("")
                .isBlank()) {
            problems.add("identity.provider-admin.credentials is missing");
        }
        var webApp = binder.bind("identity.web-app-url", String.class).orElse("");
        if (isDevelopmentIssuer(webApp)) {
            problems.add("identity.web-app-url " + webApp + " is plain HTTP or on this machine");
        }
        var linkApproval = binder.bind("hosts.link.web-app-url", String.class).orElse("");
        if (isDevelopmentIssuer(linkApproval)) {
            problems.add("hosts.link.web-app-url " + linkApproval + " is plain HTTP or on this machine");
        }
        var emailLinks = binder.bind("notifications.web-app-url", String.class).orElse("");
        if (isDevelopmentIssuer(emailLinks)) {
            problems.add("notifications.web-app-url " + emailLinks + " is plain HTTP or on this machine");
        }
        var paidHosts = binder.bind("payouts.host-site-url", String.class).orElse("");
        if (!paidHosts.isEmpty() && isDevelopmentIssuer(paidHosts)) {
            problems.add("payouts.host-site-url " + paidHosts + " is plain HTTP or on this machine");
        }
        var hostLinks = binder.bind("notifications.host-site-url", String.class).orElse("");
        if (isDevelopmentIssuer(hostLinks)) {
            problems.add("notifications.host-site-url " + hostLinks + " is plain HTTP or on this machine");
        }
        var adminLinks =
                binder.bind("notifications.admin-site-url", String.class).orElse("");
        if (isDevelopmentIssuer(adminLinks)) {
            problems.add("notifications.admin-site-url " + adminLinks + " is plain HTTP or on this machine");
        }
        var from = binder.bind("notifications.email.from", String.class).orElse("");
        if (from.toLowerCase(Locale.ROOT).contains("localhost")) {
            problems.add("notifications.email.from " + from + " is on this machine");
        }
        if (!from.isBlank() && !isOurDomain(from, emailLinks)) {
            // Never the address itself: the log takes no email address, ours included.
            problems.add("notifications.email.from isn't on the web app's domain");
        }
        if (!binder.bind("notifications.email.webhook-secret", String.class)
                .orElse("")
                .strip()
                .startsWith("whsec_")) {
            problems.add("notifications.email.webhook-secret is missing");
        }
        for (var credential : List.of("spring.mail.username", "spring.mail.password")) {
            if (binder.bind(credential, String.class).orElse("").isBlank()) {
                problems.add(credential + " is missing");
            }
        }
        var mailHost = binder.bind("spring.mail.host", String.class).orElse("");
        if (mailHost.isBlank() || LOCAL_HOSTS.contains(mailHost.strip().toLowerCase(Locale.ROOT))) {
            problems.add("spring.mail.host is " + (mailHost.isBlank() ? "missing" : mailHost + ", on this machine"));
        }
        var emailProvider =
                binder.bind("notifications.email.provider", String.class).orElse("smtp");
        if (!"smtp".equalsIgnoreCase(emailProvider)) {
            problems.add("notifications.email.provider is " + emailProvider + ", not smtp");
        }
        if (binder.bind("identity.invite-code-key", String.class).orElse("").isBlank()) {
            problems.add("identity.invite-code-key is missing");
        }
        if (binder.bind("messaging.seal-key", String.class).orElse("").isBlank()) {
            problems.add("messaging.seal-key is missing");
        }
        var committed = committedTestValues();
        for (var key : SECRET_KEYS) {
            var value = binder.bind(key, String.class).orElse("").strip();
            if (!value.isEmpty() && value.equals(committed.getProperty(key))) {
                problems.add(key + " is the tests' committed value");
            }
        }
        if (!binder.bind("identity.invite-only", Boolean.class).orElse(true)) {
            problems.add("identity.invite-only is false");
        }
        for (var signal : OTLP_ENDPOINTS.entrySet()) {
            var url = binder.bind(signal.getKey(), String.class).orElse("");
            if (url.isBlank() || url.contains("${")) {
                problems.add(signal.getKey() + " is missing");
            } else if (isDevelopmentIssuer(url)) {
                problems.add(signal.getKey() + " " + url + " is plain HTTP or on this machine");
            }
            // An operator command (the ops profile) runs for seconds and serves nothing: it sends no meters, whose
            // series
            // would end at once, but its traces and logs still go out.
            boolean commandsMeters =
                    environment.matchesProfiles("ops") && signal.getKey().startsWith("management.otlp.metrics");
            if (!commandsMeters
                    && !binder.bind(signal.getValue(), Boolean.class).orElse(true)) {
                problems.add(signal.getValue() + " is false");
            }
        }
        var heldBy = binder.bind("backups.held-by", String.class).orElse(BackupProperties.WAL_G);
        if (!BackupProperties.CLOUDNATIVE_PG.equals(heldBy)) {
            problems.add(
                    "backups.held-by is " + heldBy + ", not cloudnative-pg: production's backups are CloudNativePG's");
        }
        if (binder.bind("backups.create-bucket", Boolean.class).orElse(false)) {
            problems.add("backups.create-bucket is true");
        }
        // TLS to the database and Valkey, each checked against its CA (ADR 0062): the compose stack's plain connections
        // are development's.
        if (!binder.bind("spring.datasource.url", String.class).orElse("").contains("sslmode=verify-full")) {
            problems.add("spring.datasource.url doesn't check the database's certificate (sslmode=verify-full)");
        }
        for (var setting : List.of("database.standby-url", "database.direct-url")) {
            var url = binder.bind(setting, String.class).orElse("");
            if (!url.isBlank() && !url.contains("sslmode=verify-full")) {
                problems.add(setting + " doesn't check the database's certificate (sslmode=verify-full)");
            }
        }
        if (!binder.bind("spring.data.redis.url", String.class).orElse("").startsWith("rediss://")) {
            problems.add("spring.data.redis.url isn't TLS (rediss://)");
        }
        var rpId = binder.bind("identity.admin.passkeys.rp-id", String.class).orElse("localhost");
        if (rpId.isBlank() || "localhost".equals(rpId.strip())) {
            problems.add("identity.admin.passkeys.rp-id is " + rpId + ", the development value");
        }
        // The admin site (ADR 0058): the one origin of /admin/v1 and of an admin's passkeys, so it must be set, real,
        // and
        // on the passkeys' domain.
        var admin = WebOrigins.of(environment).admin();
        if (admin.isEmpty()) {
            problems.add("web.admin-origins is missing, so nobody could reach the admin console");
        }
        for (var origin : admin) {
            if (isDevelopmentOrigin(origin)) {
                problems.add("admin origin " + origin + " is *, plain HTTP or on this machine");
            } else if (!WebOrigins.coversHost(rpId, origin)) {
                problems.add("admin origin " + origin + " isn't on the passkeys' domain " + rpId.strip());
            }
        }
        for (var floor : PRODUCTION_FLOORS.entrySet()) {
            var value = binder.bind(floor.getKey(), Duration.class).orElse(floor.getValue());
            if (value.compareTo(floor.getValue()) < 0) {
                problems.add(floor.getKey() + " is " + value + ", shorter than production's " + floor.getValue());
            }
        }
        if (binder.bind("identity.approvals.cooling-money", Duration.class)
                        .orElse(MIN_COOLING_MONEY)
                        .compareTo(MIN_COOLING_MONEY)
                < 0) {
            problems.add("identity.approvals.cooling-money is shorter than an hour");
        }
        if (binder.bind("identity.approvals.cooling-access", Duration.class)
                        .orElse(MIN_COOLING_ACCESS)
                        .compareTo(MIN_COOLING_ACCESS)
                < 0) {
            problems.add("identity.approvals.cooling-access is shorter than a day");
        }
        if (binder.bind("identity.approvals.refund-limit-paise", Long.class).orElse(MAX_REFUND_LIMIT)
                > MAX_REFUND_LIMIT) {
            problems.add("identity.approvals.refund-limit-paise is above ₹2,000");
        }
        if (binder.bind("billing.credits.at-once-paise", Long.class).orElse(MAX_CREDIT_AT_ONCE) > MAX_CREDIT_AT_ONCE) {
            problems.add("billing.credits.at-once-paise is above ₹1,000");
        }
        if (binder.bind("billing.credits.at-once-day-paise", Long.class).orElse(MAX_CREDIT_AT_ONCE_A_DAY)
                > MAX_CREDIT_AT_ONCE_A_DAY) {
            problems.add("billing.credits.at-once-day-paise is above ₹5,000");
        }
        if (binder.bind("console.seed.allowed", Boolean.class).orElse(false)) {
            problems.add("console.seed.allowed is true: made-up data is for a local stack only");
        }
        if (!binder.bind("e2e.clock-file", String.class).orElse("").isBlank()) {
            problems.add("e2e.clock-file is set: only the end-to-end suite may move time");
        }
        for (var list : SANCTIONS_LISTS) {
            if (binder.bind(list, String.class).orElse("").isBlank()) {
                problems.add(list + " is missing: payees would be screened against nothing");
            }
        }
        var auditEndpoint =
                binder.bind("identity.audit.offsite.endpoint", String.class).orElse("");
        if (auditEndpoint.isBlank()) {
            problems.add("identity.audit.offsite.endpoint is missing");
        } else if (isDevelopmentIssuer(auditEndpoint)) {
            problems.add("identity.audit.offsite.endpoint " + auditEndpoint + " is plain HTTP or on this machine");
        }
        for (var setting : AUDIT_OFFSITE_SETTINGS) {
            if (binder.bind(setting, String.class).orElse("").isBlank()) {
                problems.add(setting + " is missing");
            }
        }
        var forwardedHeaders =
                binder.bind("server.forward-headers-strategy", String.class).orElse("none");
        if (!"none".equalsIgnoreCase(forwardedHeaders.strip())
                && binder.bind("server.tomcat.remoteip.internal-proxies", String.class)
                        .orElse("")
                        .isBlank()) {
            problems.add("server.forward-headers-strategy is " + forwardedHeaders
                    + " without server.tomcat.remoteip.internal-proxies, the ingress's addresses");
        }
        if (environment.matchesProfiles("real")) {
            problems.add("the real profile is on, which is a local stack's");
        }
        for (var limit : FREE_TIER_LIMITS.keySet()) {
            if (binder.bind(limit, String.class).isBound()) {
                problems.add(limit + " is set, a development stack's limit");
            }
        }
        var faults =
                binder.bind("web.faults.server-error-percent", Integer.class).orElse(0);
        if (faults > 0) {
            problems.add("web.faults.server-error-percent is " + faults + ", which fails API calls on purpose");
        }
        problems.addAll(paymentProblems(binder));
        problems.addAll(payoutProblems(binder));
        problems.addAll(imageProblems(binder));
        new TreeMap<>(PRODUCTION_LIMITS).forEach((name, ceiling) -> {
            var value = binder.bind(name, Integer.class);
            if (value.isBound() && value.get() > ceiling) {
                problems.add(name + " is " + value.get() + ", above production's " + ceiling);
            }
        });
        return problems;
    }

    private static String stripeKey(Binder binder) {
        return binder.bind("stripe.secret-key", String.class).orElse("").strip();
    }

    /**
     * Money in (ADR 0039): production may run without Razorpay (payments off), but with a key only live keys, Razorpay's
     * own API, a webhook secret, and a GSTIN, legal name and address to put on the invoices; and never TCS, which
     * isn't built.
     */
    static List<String> paymentProblems(Binder binder) {
        var problems = new ArrayList<String>();
        var stripeUrl = binder.bind("stripe.api-url", String.class).orElse("https://api.stripe.com");
        if (!stripeUrl.strip().replaceAll("/+$", "").equals("https://api.stripe.com")) {
            problems.add("stripe.api-url " + stripeUrl + " isn't Stripe's");
        }
        if (!stripeKey(binder).isEmpty()) {
            problems.add("stripe.secret-key is a test key, and production takes no pretend money");
        }
        var paidBackTo = binder.bind("billing.web-app-url", String.class).orElse("");
        if (!paidBackTo.isEmpty() && isDevelopmentIssuer(paidBackTo)) {
            problems.add("billing.web-app-url " + paidBackTo + " is plain HTTP or on this machine");
        }
        var apiUrl = binder.bind("billing.razorpay.api-url", String.class).orElse("https://api.razorpay.com");
        if (!apiUrl.strip().replaceAll("/+$", "").equals("https://api.razorpay.com")) {
            problems.add("billing.razorpay.api-url " + apiUrl + " isn't Razorpay's");
        }
        var keyId =
                binder.bind("billing.razorpay.key-id", String.class).orElse("").strip();
        if (keyId.isEmpty()) {
            return problems;
        }
        if (!keyId.startsWith("rzp_live_")) {
            problems.add("billing.razorpay.key-id isn't a live key");
        }
        if (binder.bind("billing.razorpay.webhook-secret", String.class)
                .orElse("")
                .isBlank()) {
            problems.add("billing.razorpay.webhook-secret is missing");
        }
        for (var field : List.of("legal.invoicing.gstin", "legal.invoicing.legal-name", "legal.invoicing.address")) {
            if (binder.bind(field, String.class).orElse("").isBlank()) {
                problems.add(field + " is missing, and live payments need it on their invoices");
            }
        }
        return problems;
    }

    /**
     * Renters' own images (ADR 0042): only linux/amd64 and no development registry at a private address; and, only when
     * {@code images.enabled}, the scanner's limits (every size, count and time limit set above zero), its token and the
     * registry tokens' key. Off, production needs none of them.
     */
    static List<String> imageProblems(Binder binder) {
        var problems = new ArrayList<String>();
        var platform = binder.bind("images.platform", String.class)
                .orElse("linux/amd64")
                .strip();
        if (!platform.equals("linux/amd64")) {
            problems.add("images.platform is " + platform + ", not linux/amd64");
        }
        if (!binder.bind("images.dev-registries", Bindable.listOf(String.class))
                .orElse(List.of())
                .isEmpty()) {
            problems.add("images.dev-registries names development registries");
        }
        if (!binder.bind("images.enabled", Boolean.class).orElse(false)) {
            return problems;
        }
        for (var limit : List.of("max-compressed", "max-layer-unpacked", "max-image-unpacked")) {
            var size = binder.bind("images." + limit, DataSize.class);
            if (!size.isBound() || size.get().toBytes() <= 0) {
                problems.add("images." + limit + " is missing or zero, and images.enabled needs the scanner's limits");
            }
        }
        for (var limit : List.of("pull-time-limit", "check-deadline", "claim-lasts")) {
            var time = binder.bind("images." + limit, Duration.class);
            if (!time.isBound() || time.get().isZero() || time.get().isNegative()) {
                problems.add("images." + limit + " is missing or zero, and images.enabled needs the scanner's limits");
            }
        }
        if (binder.bind("images.max-layers", Integer.class).orElse(0) < 1) {
            problems.add("images.max-layers is missing or zero, and images.enabled needs the scanner's limits");
        }
        if (binder.bind("images.scanner.token", String.class).orElse("").strip().length() < 32) {
            problems.add("images.scanner.token is missing or shorter than 32 characters");
        }
        if (binder.bind("images.registry-token.key", String.class).orElse("").isBlank()) {
            problems.add("images.registry-token.key is missing");
        }
        return problems;
    }

    /**
     * Money out (ADR 0040): production may run without RazorpayX (payouts off), but always with a PAN key and never the
     * fake PAN check; with a key, only live keys, Razorpay's own API, a webhook secret and the account to pay from, and
     * only once the CA has confirmed the TDS settings.
     */
    static List<String> payoutProblems(Binder binder) {
        var problems = new ArrayList<String>();
        if (binder.bind("payouts.pan.key", String.class).orElse("").isBlank()) {
            problems.add("payouts.pan.key is missing");
        }
        if (binder.bind("payouts.pan.verifier", String.class)
                .orElse("manual")
                .strip()
                .equalsIgnoreCase("fake")) {
            problems.add("payouts.pan.verifier is fake");
        }
        var apiUrl = binder.bind("payouts.razorpayx.api-url", String.class).orElse("https://api.razorpay.com");
        if (!apiUrl.strip().replaceAll("/+$", "").equals("https://api.razorpay.com")) {
            problems.add("payouts.razorpayx.api-url " + apiUrl + " isn't Razorpay's");
        }
        var keyId =
                binder.bind("payouts.razorpayx.key-id", String.class).orElse("").strip();
        if (keyId.isEmpty()) {
            return problems;
        }
        if (!keyId.startsWith("rzp_live_")) {
            problems.add("payouts.razorpayx.key-id isn't a live key");
        }
        for (var field : List.of("payouts.razorpayx.webhook-secret", "payouts.razorpayx.account-number")) {
            if (binder.bind(field, String.class).orElse("").isBlank()) {
                problems.add(field + " is missing");
            }
        }
        if (!binder.bind("legal.tds.confirmed", Boolean.class).orElse(false)) {
            problems.add("legal.tds.confirmed is false, and live payouts deduct tax only as the CA has confirmed");
        }
        return problems;
    }

    /** The values application-test.yaml commits, read from the classpath; empty if it isn't there. */
    private static Properties committedTestValues() {
        var values = new Properties();
        var resource = new ClassPathResource("application-test.yaml");
        if (!resource.exists()) {
            return values;
        }
        try {
            for (var source : new YamlPropertySourceLoader().load("committed-test-values", resource)) {
                for (var key : SECRET_KEYS) {
                    var value = source.getProperty(key);
                    if (value != null) {
                        values.setProperty(key, value.toString().strip());
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("application-test.yaml can't be read", e);
        }
        return values;
    }

    /**
     * Whether the sender's address is on the web app's domain or one under it: {@code notifications@mail.idleo.in} for
     * {@code https://app.idleo.in}, whose domain is {@code idleo.in}. A provider sends only from a domain whose DNS we
     * control (docs/runbooks/email.md).
     */
    static boolean isOurDomain(String from, String webAppUrl) {
        try {
            var host = URI.create(webAppUrl.strip()).getHost();
            if (host == null || !host.contains(".")) {
                return false;
            }
            var site = host.toLowerCase(Locale.ROOT).substring(host.indexOf('.') + 1);
            var address = from.contains("<") ? from.substring(from.indexOf('<') + 1, from.lastIndexOf('>')) : from;
            var domain = address.substring(address.lastIndexOf('@') + 1).strip().toLowerCase(Locale.ROOT);
            return site.contains(".") ? domain.equals(site) || domain.endsWith("." + site) : domain.equals(host);
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return false;
        }
    }

    private static boolean isDevelopmentOrigin(String origin) {
        var trimmed = origin.strip();
        return trimmed.contains("*") || isDevelopmentIssuer(trimmed);
    }

    private static boolean isDevelopmentIssuer(String issuerUri) {
        try {
            var uri = URI.create(issuerUri.strip());
            var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            var host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            return !scheme.equals("https") || LOCAL_HOSTS.contains(host);
        } catch (IllegalArgumentException e) {
            return true;
        }
    }
}
