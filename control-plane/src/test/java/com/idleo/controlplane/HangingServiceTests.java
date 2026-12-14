package com.idleo.controlplane;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * A service that takes the connection and then never answers, or stops halfway, ends each call at its timeout and keeps
 * its trouble to itself (ADR 0072).
 */
class HangingServiceTests {

    private static final Duration TIMEOUT = Duration.ofMillis(400);

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    private HttpRequest request(HangingServer server) {
        return request(server, TIMEOUT);
    }

    private HttpRequest request(HangingServer server, Duration timeout) {
        return HttpRequest.newBuilder(server.url().resolve("/v1/orders"))
                .timeout(timeout)
                .GET()
                .build();
    }

    private static long millisSince(long start) {
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    @Test
    void oneThatNeverAnswersEndsAtTheTimeout() throws Exception {
        try (var server = HangingServer.silent()) {
            long start = System.nanoTime();
            assertThatThrownBy(() -> OutsideService.send(http, request(server), HttpResponse.BodyHandlers.ofString()))
                    .isInstanceOf(HttpTimeoutException.class);
            assertThat(millisSince(start)).isBetween(TIMEOUT.toMillis() - 50, 2_000L);
        }
    }

    @Test
    void oneThatStopsAfterItsHeadersEndsAtTheTimeoutToo() throws Exception {
        // HttpClient's own timeout ends at the headers: without the bound this call would wait for ever.
        try (var server = HangingServer.stopsAfterTheHeaders()) {
            long start = System.nanoTime();
            assertThatThrownBy(() -> OutsideService.send(http, request(server), HttpResponse.BodyHandlers.ofString()))
                    .isInstanceOf(HttpTimeoutException.class);
            assertThat(millisSince(start)).isBetween(TIMEOUT.toMillis() - 50, 2_000L);
        }
    }

    @Test
    void aFileReadAsItArrivesThatStopsHalfwayIsClosedAtTheTimeout() throws Exception {
        // As the sanctions lists are read: the answer is handed over at its headers, and the reader waits on the rest.
        try (var server = HangingServer.stopsAfterTheHeaders()) {
            long start = System.nanoTime();
            var answer = OutsideService.send(http, request(server), HttpResponse.BodyHandlers.ofInputStream());
            try (var body = answer.body()) {
                assertThatThrownBy(body::readAllBytes).isInstanceOf(IOException.class);
            }
            assertThat(millisSince(start)).isBetween(TIMEOUT.toMillis() - 50, 2_000L);
        }
    }

    @Test
    void aCallWithoutATimeoutIsNeverSent() throws Exception {
        try (var server = HangingServer.silent()) {
            var unbounded = HttpRequest.newBuilder(server.url()).GET().build();
            assertThatThrownBy(() -> OutsideService.send(http, unbounded, HttpResponse.BodyHandlers.ofString()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(server.connections()).isZero();
        }
    }

    @Test
    void hangingCallsHoldOnlyTheirOwnPlacesAndThenItIsLeftAlone() throws Exception {
        int atOnce = 2;
        var service = new OutsideService(
                "partner", atOnce, Duration.ofMinutes(1), new SimpleMeterRegistry(), System::nanoTime);
        try (var server = HangingServer.stopsAfterTheHeaders()) {
            var hanging = new ArrayList<CompletableFuture<Throwable>>();
            for (int n = 0; n < atOnce; n++) {
                // Longer than the half second a call waits for a place.
                hanging.add(CompletableFuture.supplyAsync(() -> failure(service, server, Duration.ofMillis(1_500))));
            }
            while (server.connections() < atOnce) {
                Thread.onSpinWait();
            }

            // Both places are taken: a third call waits half a second for one, and is refused unsent.
            assertThatThrownBy(() -> call(service, server, TIMEOUT)).isInstanceOf(OutsideService.Unavailable.class);
            assertThat(server.connections()).isEqualTo(atOnce);
            for (var call : hanging) {
                assertThat(call.join()).isInstanceOf(HttpTimeoutException.class);
            }

            // Five hangs in a row and it isn't called at all: no thread waits on it while it's paused.
            for (int n = atOnce; n < OutsideService.FAILURES; n++) {
                assertThatThrownBy(() -> call(service, server, TIMEOUT)).isInstanceOf(HttpTimeoutException.class);
            }
            long start = System.nanoTime();
            assertThatThrownBy(() -> call(service, server, TIMEOUT)).isInstanceOf(OutsideService.Unavailable.class);
            assertThat(millisSince(start)).isLessThan(100);
            assertThat(server.connections()).isEqualTo(OutsideService.FAILURES);
        }
    }

    private HttpResponse<String> call(OutsideService service, HangingServer server, Duration timeout)
            throws IOException, InterruptedException {
        return service.call(
                () -> OutsideService.send(http, request(server, timeout), HttpResponse.BodyHandlers.ofString()),
                answer -> answer.statusCode() >= 500);
    }

    private Throwable failure(OutsideService service, HangingServer server, Duration timeout) {
        try {
            call(service, server, timeout);
            return new AssertionError("it answered");
        } catch (IOException | InterruptedException e) {
            return e;
        }
    }

    @Test
    void everyCallOverHttpIsBoundedWhole() {
        noClasses()
                .that()
                .doNotHaveFullyQualifiedName(OutsideService.class.getName())
                .should()
                .callMethod(HttpClient.class, "send", HttpRequest.class, HttpResponse.BodyHandler.class)
                .orShould()
                .callMethod(HttpClient.class, "sendAsync", HttpRequest.class, HttpResponse.BodyHandler.class)
                .because("HttpClient's timeout ends at the headers; OutsideService.send bounds the whole answer")
                .check(new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages("com.idleo.controlplane"));
    }
}
