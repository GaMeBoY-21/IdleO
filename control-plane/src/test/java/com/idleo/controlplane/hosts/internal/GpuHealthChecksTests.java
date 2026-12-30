package com.idleo.controlplane.hosts.internal;

import static com.idleo.controlplane.hosts.HostAgentReports.Slowdown.BATTERY;
import static com.idleo.controlplane.hosts.HostAgentReports.Slowdown.HEAT;
import static com.idleo.controlplane.hosts.HostAgentReports.Slowdown.OTHER_PROGRAM;
import static com.idleo.controlplane.hosts.HostAgentReports.Slowdown.POWER_LIMIT;
import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.hosts.HostAgentReports.GpuHealth;
import com.idleo.controlplane.hosts.HostAgentReports.Slowdown;
import com.idleo.controlplane.hosts.internal.GpuHealthChecks.Expected;
import com.idleo.controlplane.hosts.internal.GpuHealthChecks.Verdict;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Healthy, or slowed and by what (ADR 0107), case by case. */
class GpuHealthChecksTests {

    private static final Expected KNOWN = new Expected(900, 566);
    private static final Expected NOTHING = new Expected(null, 566);

    private record Case(String name, Expected expected, GpuHealth health, Verdict verdict) {}

    private static GpuHealth health(
            int first, int steady, int maxTempC, @Nullable Integer limitW, String driver, Slowdown... slowed) {
        return new GpuHealth(
                "GPU-1", first, steady, 2, 600, 45, maxTempC, 1800, 1600, 75, limitW, 80, Set.of(slowed), driver);
    }

    @Test
    void theHealthDecisionByTable() {
        var cases = List.of(
                new Case("at its speed", KNOWN, health(1200, 1000, 80, 80, "566.36"), Verdict.HEALTHY),
                new Case("exactly the floor", KNOWN, health(1200, 900, 92, 80, "566.36", HEAT), Verdict.HEALTHY),
                new Case("stopped as too hot", KNOWN, health(1200, 0, 95, 80, "566.36"), Verdict.HEAT),
                new Case("short, throttled by heat", KNOWN, health(1200, 700, 80, 80, "566.36", HEAT), Verdict.HEAT),
                new Case("short and very hot", KNOWN, health(1200, 700, 87, 80, "566.36"), Verdict.HEAT),
                new Case("heat before power", KNOWN, health(1200, 700, 80, 60, "566.36", HEAT, BATTERY), Verdict.HEAT),
                new Case("on a weak supply", KNOWN, health(1200, 700, 75, 80, "566.36", BATTERY), Verdict.BATTERY),
                new Case("turned down", KNOWN, health(1200, 700, 75, 60, "566.36"), Verdict.POWER_LIMIT),
                new Case("shared", KNOWN, health(1200, 700, 75, 80, "566.36", OTHER_PROGRAM), Verdict.OTHER_PROGRAM),
                new Case("an old driver", KNOWN, health(1200, 700, 75, 80, "536.23", POWER_LIMIT), Verdict.OLD_DRIVER),
                new Case("at its cap", KNOWN, health(1200, 700, 75, 80, "566.36", POWER_LIMIT), Verdict.POWER_LIMIT),
                new Case("no reason found", KNOWN, health(1200, 700, 75, 80, "566.36"), Verdict.SLOW),
                new Case("nothing to compare", NOTHING, health(1000, 900, 80, 80, "566.36"), Verdict.UNKNOWN),
                new Case("fell off when hot", NOTHING, health(1000, 600, 80, 80, "566.36", HEAT), Verdict.HEAT));

        for (var each : cases) {
            assertThat(GpuHealthChecks.decide(each.health(), each.expected()))
                    .as(each.name())
                    .isEqualTo(each.verdict());
        }
    }
}
