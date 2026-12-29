package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.Template;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** {@code api/lent-memory.json}: the one table of laptops the control plane and the app answer alike. */
class LentMemoryTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void everyLaptopIsLentAndOfferedAsTheTableSays() throws IOException {
        var table = JSON.readTree(Files.readString(Path.of("../api/lent-memory.json")));
        var templates = new ArrayList<Template>();
        try (var in = Files.newInputStream(Path.of("../templates/catalog.yaml"))) {
            var catalog = TemplateCatalog.parse(in);
            for (var named : table.get("templates").properties()) {
                var template = catalog.get(named.getKey());
                assertThat(template.minMemoryMb())
                        .isEqualTo(named.getValue().get("least_mb").asInt());
                assertThat(template.memoryMb())
                        .isEqualTo(named.getValue().get("most_mb").asInt());
                templates.add(template);
            }
        }
        for (var row : table.get("laptops")) {
            var name = row.get("laptop").asString();
            int total = row.get("total_mb").asInt();
            var linux = row.get("linux_mb").isNull()
                    ? null
                    : Integer.valueOf(row.get("linux_mb").asInt());
            int lends = row.get("lends_mb").asInt();
            // An app that says what Linux has says what it lends; an older one says its owner's share alone.
            int said = linux == null ? total * row.get("share_percent").asInt() / 100 : lends;
            var laptop = laptop(new SchedulableHosts.Facts(
                    null, null, total, said, null, null, null, null, null, null, "new", true, linux, null));

            assertThat(GpuNeeds.lends(laptop.facts())).as(name).isEqualTo(lends);
            for (var template : templates) {
                var needs = new GpuNeeds(0, 0, template.minMemoryMb(), null, false);
                assertThat(!needs.missing(laptop, 0).contains(GpuNeeds.Missing.MEMORY))
                        .as("%s, %s", name, template.id())
                        .isEqualTo(row.get("takes").asBoolean());
            }
            // What an offer carries is never more than the app itself would give, so it is accepted.
            if (row.get("takes").asBoolean()) {
                assertThat(Math.min(lends, templates.getFirst().memoryMb()))
                        .as(name)
                        .isLessThanOrEqualTo(said);
            }
        }
    }

    /**
     * A new install's disk limit is 40 GB at least, and the Linux space and the job image take about 21 GB of it (ADR
     * 0096): a fine-tune of a 4 GB model on 1 GB of examples has to fit in what's left.
     */
    @Test
    void aFineTuneFitsOnANewInstallsDiskLimit() throws IOException {
        try (var in = Files.newInputStream(Path.of("../templates/catalog.yaml"))) {
            var fineTune = TemplateCatalog.parse(in).get("fine-tune-qlora");
            assertThat(SessionDisk.neededMb(fineTune, 5L << 30)).isLessThanOrEqualTo((40 - 21) * 1024);
        }
    }

    private static SchedulableHosts.Candidate laptop(SchedulableHosts.Facts facts) {
        return new SchedulableHosts.Candidate(
                UUID.randomUUID(),
                HourlyPrice.of(600, "INR"),
                "IN",
                85,
                "GPU-1",
                8192,
                "NVIDIA GeForce RTX 4060 Laptop GPU",
                0,
                false,
                0.5,
                0.5,
                "591.44",
                null,
                UUID.randomUUID(),
                UUID.randomUUID(),
                facts);
    }
}
