package com.idleo.controlplane;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The server's processor, memory and network (ADR 0036), read from Linux's /proc by the control plane itself, so they
 * need no other program and no privilege: a container sees the whole server's {@code meminfo} and {@code stat}, and its
 * own {@code net/snmp}.
 *
 * <ul>
 *   <li>{@code server.memory.used}: the share of the server's memory that can't be given to anything new (0 to 1);
 *   <li>{@code server.cpu.busy}: the share of all its processors' time spent working since the last reading;
 *   <li>{@code server.network.retransmitted}: the share of this instance's TCP segments sent again since the last
 *       reading, which is what a bad network looks like from inside.
 * </ul>
 *
 * Where there is no /proc (a developer's Mac) there are no such meters.
 */
@Component
class ServerMeters {

    /** Fewer segments than this since the last reading say nothing about the network. */
    private static final long ENOUGH_SEGMENTS = 1000;

    private final Path proc;
    private long[] cpu = new long[2];
    private long[] segments = new long[2];

    @Autowired
    ServerMeters(MeterRegistry registry) {
        this(registry, Path.of("/proc"));
    }

    ServerMeters(MeterRegistry registry, Path proc) {
        this.proc = proc;
        if (Files.isReadable(proc.resolve("meminfo"))) {
            Gauge.builder("server.memory.used", this, ServerMeters::memoryUsed)
                    .description("The share of the server's memory in use and not reclaimable")
                    .register(registry);
        }
        if (Files.isReadable(proc.resolve("stat"))) {
            cpu = cpuTimes();
            Gauge.builder("server.cpu.busy", this, ServerMeters::cpuBusy)
                    .description("The share of the server's processor time spent working")
                    .register(registry);
        }
        if (Files.isReadable(proc.resolve("net/snmp"))) {
            segments = tcpSegments();
            Gauge.builder("server.network.retransmitted", this, ServerMeters::retransmitted)
                    .description("The share of TCP segments sent that had to be sent again")
                    .register(registry);
        }
    }

    double memoryUsed() {
        var lines = lines("meminfo");
        double total = kilobytes(lines, "MemTotal:");
        double available = kilobytes(lines, "MemAvailable:");
        return total > 0 && available >= 0 ? 1 - available / total : Double.NaN;
    }

    synchronized double cpuBusy() {
        var now = cpuTimes();
        long busy = now[0] - cpu[0];
        long all = now[1] - cpu[1];
        cpu = now;
        return all > 0 ? (double) busy / all : Double.NaN;
    }

    synchronized double retransmitted() {
        var now = tcpSegments();
        long sent = now[0] - segments[0];
        long again = now[1] - segments[1];
        if (sent < ENOUGH_SEGMENTS) {
            // Kept, so a quiet server's readings add up until they say something.
            return 0;
        }
        segments = now;
        return (double) again / sent;
    }

    /** Working and all processor time so far, from stat's first line: idle and waiting for disks aren't work. */
    private long[] cpuTimes() {
        for (var line : lines("stat")) {
            if (line.startsWith("cpu ")) {
                var fields = line.substring(4).strip().split(" +");
                // user nice system idle iowait irq softirq steal; guest time is already counted in user and nice.
                var times = Arrays.stream(fields)
                        .limit(8)
                        .mapToLong(Long::parseLong)
                        .toArray();
                long all = Arrays.stream(times).sum();
                long resting = times.length > 4 ? times[3] + times[4] : 0;
                return new long[] {all - resting, all};
            }
        }
        return new long[2];
    }

    /** TCP's segments sent and sent again so far: snmp's {@code Tcp:} line of names, then its line of figures. */
    private long[] tcpSegments() {
        var tcp = lines("net/snmp").stream()
                .filter(line -> line.startsWith("Tcp:"))
                .map(line -> line.split(" +"))
                .toList();
        if (tcp.size() < 2) {
            return new long[2];
        }
        var names = Arrays.asList(tcp.get(0));
        int out = names.indexOf("OutSegs");
        int again = names.indexOf("RetransSegs");
        return out < 0 || again < 0
                ? new long[2]
                : new long[] {Long.parseLong(tcp.get(1)[out]), Long.parseLong(tcp.get(1)[again])};
    }

    private static double kilobytes(List<String> lines, String name) {
        return lines.stream()
                .filter(line -> line.startsWith(name))
                .map(line -> Double.parseDouble(
                        line.substring(name.length()).replace("kB", "").strip()))
                .findFirst()
                .orElse(-1.0);
    }

    private List<String> lines(String file) {
        try {
            return Files.readAllLines(proc.resolve(file));
        } catch (IOException gone) {
            return List.of();
        }
    }
}
