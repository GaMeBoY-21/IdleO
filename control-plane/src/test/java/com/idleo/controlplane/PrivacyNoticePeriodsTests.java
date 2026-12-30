package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.io.FileSystemResource;

/**
 * The privacy notice promises how long things are kept; settings keep them. This holds one to the other, both ways: every
 * period the notice states is one of the promises below and equals its setting, and every retention period that's set is
 * either promised or named here as one the notice doesn't list, with why. It reads what production runs: the base
 * settings with the cluster's and prod's over them.
 */
class PrivacyNoticePeriodsTests {

    private static final Path ROOT = Path.of("..");
    private static final Properties SETTINGS = settings();

    /** The notice's words, as they stand, and every place the period in them is set. */
    private record Promise(String words, List<Source> sources) {}

    private record Source(String name, Duration period) {}

    private static final List<Promise> PROMISES = List.of(
            promise("We keep money records like these for 8 years", setting("legal.retention.money-records")),
            promise("requires us to keep them for 180 days", serverLogs(), apiAuditLog()),
            promise("a deleted one's words for 30 days", setting("retention.periods.message-deleted-words")),
            promise("measurements for 14 days", grafanaCloud()),
            promise("an unfinished upload a day", setting("sessions.uploads.pending-ttl")),
            promise("an upload 30 days after a session last used it", setting("sessions.uploads.ready-ttl")),
            promise("checkpoints 7 days after a session ends", setting("retention.periods.checkpoints")),
            promise("results and logs 30 days after it ends", setting("retention.periods.outputs")),
            promise("registry's token 30 days after it was last used", setting("legal.retention.registry-tokens")),
            promise("the image's record 180 days", setting("retention.periods.images")),
            promise("which we watch for misuse, 90 days", setting("legal.retention.behaviour")),
            promise("a year after it's settled", setting("legal.retention.abuse-reviews")),
            promise("renting to each other, a year", setting("retention.periods.paired-rentals")),
            promise("(its settings and input links), 30 days", setting("retention.periods.agent-commands")),
            promise("matched to a machine, a year", setting("retention.periods.offers")),
            promise("when each was online, 90 days", setting("retention.periods.presence-changes")),
            promise(
                    "and each speed measurement, 90 days",
                    setting("retention.periods.health-days"),
                    setting("retention.periods.gpu-health")),
            promise("the self-tests you asked for 30 days", setting("retention.periods.self-test-runs")),
            promise("the results of self-tests 60 days", setting("retention.periods.self-test-results")),
            promise("what setup measured, a year", setting("retention.periods.install-events")),
            promise("a link to add a machine, 7 days", setting("retention.periods.host-links")),
            promise("the security log, a year", setting("legal.retention.security-events")),
            promise(
                    "a sign-in code's record, 2 days",
                    setting("retention.periods.email-codes"),
                    setting("retention.periods.phone-code-requests")),
            promise("a device sign-in, 7 days", setting("retention.periods.cli-logins")),
            promise("tries at a code, a day", setting("retention.periods.activation-attempts")),
            promise("notices, a year", setting("retention.periods.notifications")),
            promise("a year after they're resolved", setting("legal.retention.support-tickets")),
            promise("2 years after their last message", setting("retention.periods.message-threads")),
            promise("a wait for a free GPU, 30 days", setting("retention.periods.gpu-waits")),
            promise("a copy of your data, 7 days", setting("privacy.export-keep")),
            promise("looked at your data:** a year", setting("legal.retention.security-events")),
            promise("Our server's logs:** 180 days", serverLogs()),
            promise(
                    "the record of what our admins did:** 8 years",
                    setting("legal.retention.money-records"),
                    setting("legal.retention.audit-log"),
                    auditCopiesLock()),
            promise(
                    "Backups of the database are kept for 30 days",
                    setting("legal.retention.backups"),
                    withTheOlderBaseBackup(databaseBackups())),
            promise("You can ask once a day", setting("privacy.export-every")),
            promise("the copy can be downloaded for 7 days", setting("privacy.export-keep")),
            promise("You have 7 days to change your mind", setting("legal.erasure.waiting-period")),
            // Sent the moment the message arrives (SupportTests): the notice's day is the law's outer limit.
            promise(
                    "We acknowledge a complaint within 24 hours",
                    new Source("at once, by email", Duration.ofHours(24))),
            promise("resolve it within 15 days", setting("legal.support.response-due")));

    /** Set, and not in the notice's list: each with why. A new period goes here or into the notice. */
    private static final Map<String, String> NOT_LISTED = Map.ofEntries(
            Map.entry("invite-codes", "codes an admin made and nobody used: no person's"),
            Map.entry("admin-code-attempts", "our admins' own"),
            Map.entry("admin-sessions", "our admins' own"),
            Map.entry("passkey-challenges", "five minutes' use, gone within a day"),
            Map.entry("passkey-proofs", "ten minutes' use, gone within a day"),
            Map.entry("way-in-permits", "five minutes' use, gone within a day"),
            Map.entry("test-jobs", "our own jobs on a host's machine; off until one has run on a real GPU"),
            Map.entry("event-publications", "our own queue, emptied a week after delivery"),
            Map.entry("reconciliation-runs", "the wallet check's results, ids only"),
            Map.entry("topup-failures", "no payments in the pilot"),
            Map.entry("image-scans", "findings about an image, not a person"));

    private static final Pattern PERIOD = Pattern.compile("\\b(\\d+|[Aa]|one) (minute|hour|day|week|month|year)s?\\b");

    @Test
    void everyPeriodTheNoticeStatesIsWhatIsSet() throws IOException {
        var notice = read("docs/site/legal/in/privacy.md");
        var rest = notice;
        var wrong = new ArrayList<String>();
        for (var promise : PROMISES) {
            if (!notice.contains(promise.words())) {
                wrong.add("the notice no longer says: " + promise.words());
                continue;
            }
            rest = rest.replace(promise.words(), "");
            var stated = stated(promise.words());
            for (var source : promise.sources()) {
                if (!same(stated, source.period())) {
                    wrong.add("\"" + promise.words() + "\" but " + source.name() + " is "
                            + source.period().toDays() + " days");
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(PERIOD.matcher(rest).results().map(found -> found.group()))
                .as("periods the notice states that no promise here covers")
                .isEmpty();
    }

    @Test
    void everyRetentionPeriodSetIsInTheNoticeOrNamedAsNotListed() {
        var promised = PROMISES.stream()
                .flatMap(promise -> promise.sources().stream())
                .map(Source::name)
                .toList();
        var unaccounted = SETTINGS.stringPropertyNames().stream()
                .filter(key -> key.startsWith("retention.periods.") || key.startsWith("legal.retention."))
                .filter(key -> !promised.contains(key))
                .filter(key -> !NOT_LISTED.containsKey(key.substring(key.lastIndexOf('.') + 1)))
                .toList();
        assertThat(unaccounted).isEmpty();
    }

    /** The period in a promise's words: the last one, since "once a day" style words carry only one. */
    private static Duration stated(String words) {
        var found = PERIOD.matcher(words)
                .results()
                .reduce((first, second) -> second)
                .orElseThrow();
        var count = found.group(1).matches("\\d+") ? Integer.parseInt(found.group(1)) : 1;
        return switch (found.group(2)) {
            case "minute" -> Duration.ofMinutes(count);
            case "hour" -> Duration.ofHours(count);
            case "day" -> Duration.ofDays(count);
            case "week" -> Duration.ofDays(7L * count);
            case "month" -> Duration.ofDays(30L * count);
            default -> Duration.ofDays(365L * count);
        };
    }

    /** Equal, or for years, within their leap days (8 years is set as 2922 days). */
    private static boolean same(Duration stated, Duration set) {
        var years = stated.toDays() >= 365 && stated.toDays() % 365 == 0;
        return years
                ? set.minus(stated).toDays() >= 0 && set.minus(stated).toDays() <= stated.toDays() / 365 / 4 + 1
                : stated.equals(set);
    }

    private static Promise promise(String words, Source... sources) {
        return new Promise(words, List.of(sources));
    }

    private static Source setting(String key) {
        var value = Objects.requireNonNull(SETTINGS.getProperty(key), key);
        return new Source(key, DurationStyle.detectAndParse(value));
    }

    private static Source serverLogs() {
        return new Source("infra/server/keep-logs.py", days("infra/server/keep-logs.py", "KEEP_DAYS = (\\d+)"));
    }

    private static Source apiAuditLog() {
        return new Source(
                "deploy/k3s/server/config.yaml", days("deploy/k3s/server/config.yaml", "audit-log-maxage=(\\d+)"));
    }

    private static Source databaseBackups() {
        return new Source(
                "deploy/helm/idleo/values.yaml (database backups)",
                days("deploy/helm/idleo/values.yaml", "(?m)^ {4}retention: (\\d+)d$"));
    }

    /**
     * How old a backup can get under {@code kept}: the last daily base backup older than the window is kept too, a day
     * more, and a second day is spare for the deleting itself.
     */
    private static Source withTheOlderBaseBackup(Source kept) {
        return new Source(
                kept.name() + " and the base backup before it", kept.period().plusDays(2));
    }

    /** What the plan we use keeps, not a setting of ours. */
    private static Source grafanaCloud() {
        return new Source(
                "Grafana Cloud's free plan (docs/runbooks/monitoring.md)",
                days("docs/runbooks/monitoring.md", "\\| Logs \\|[^|]*, (\\d+) days kept"));
    }

    private static Source auditCopiesLock() {
        var seconds = number("ops/backup/r2-audit-lock.json", "\"maxAgeSeconds\": (\\d+)");
        return new Source("ops/backup/r2-audit-lock.json", Duration.ofSeconds(seconds));
    }

    private static Duration days(String file, String pattern) {
        return Duration.ofDays(number(file, pattern));
    }

    private static long number(String file, String pattern) {
        try {
            var found = Pattern.compile(pattern).matcher(read(file));
            assertThat(found.find()).as("%s in %s", pattern, file).isTrue();
            return Long.parseLong(found.group(1));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(String file) throws IOException {
        return Files.readString(ROOT.resolve(file));
    }

    private static Properties settings() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(
                new FileSystemResource("src/main/resources/application.yaml"),
                new FileSystemResource("src/main/resources/application-cluster.yaml"),
                new FileSystemResource("src/main/resources/application-prod.yaml"));
        return Objects.requireNonNull(yaml.getObject());
    }
}
