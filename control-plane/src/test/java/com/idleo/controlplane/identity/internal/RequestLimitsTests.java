package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

/**
 * The request limit's own rules, without a server: once per request (a stream's second dispatch isn't counted),
 * when to retry, and that an unreachable Valkey never refuses anyone.
 */
class RequestLimitsTests {

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> counters = mock(ValueOperations.class);

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-12T10:00:20Z"), ZoneOffset.UTC);
    private final RequestLimits limits = new RequestLimits(
            redis,
            new RequestLimitsProperties(
                    60, 10, 10, 120, 30, 5, 120, 3, 5, 10, 200, 20, 120, 240, 90, 60, 30, 10, 20, 5, 10, 10, 60),
            clock);

    RequestLimitsTests() {
        when(redis.opsForValue()).thenReturn(counters);
    }

    private static MockHttpServletRequest request(DispatcherType type) {
        var request = new MockHttpServletRequest("GET", "/v1/sessions/1/events");
        request.setDispatcherType(type);
        request.setRemoteAddr("10.1.1.1");
        return request;
    }

    @Test
    void overTheLimitIsA429ThatSaysWhenTheMinuteEnds() {
        when(counters.increment(anyString())).thenReturn(61L);

        assertThatThrownBy(() -> limits.preHandle(request(DispatcherType.REQUEST), new MockHttpServletResponse(), ""))
                .isInstanceOfSatisfying(ApiProblem.class, problem -> {
                    assertThat(problem.problem()).isEqualTo(Problem.RATE_LIMITED);
                    assertThat(problem.retryAfter())
                            .hasValueSatisfying(
                                    wait -> assertThat(wait.toSeconds()).isEqualTo(40));
                });
    }

    @Test
    void theConsolesSearchBoxCountsOnItsOwnPerAdmin() {
        when(counters.increment(startsWith("limits:admin-searches:"))).thenReturn(121L);
        var request = request(DispatcherType.REQUEST);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/admin/v1/search");

        assertThatThrownBy(() -> limits.preHandle(request, new MockHttpServletResponse(), ""))
                .isInstanceOfSatisfying(
                        ApiProblem.class,
                        problem -> assertThat(problem.problem()).isEqualTo(Problem.RATE_LIMITED));
        verify(counters, never()).increment(startsWith("limits:requests:"));
    }

    @Test
    void aStreamsSecondDispatchIsntCountedAgain() {
        when(counters.increment(anyString())).thenReturn(61L);

        assertThat(limits.preHandle(request(DispatcherType.ASYNC), new MockHttpServletResponse(), ""))
                .isTrue();
        verify(counters, never()).increment(anyString());
    }

    @Test
    void anUnreachableValkeyLetsTheRequestThrough() {
        when(counters.increment(anyString())).thenThrow(new QueryTimeoutException("down"));

        assertThat(limits.preHandle(request(DispatcherType.REQUEST), new MockHttpServletResponse(), ""))
                .isTrue();
    }

    @Test
    void thePublicAvailabilityIsCountedPerAddressNotPerPerson() {
        when(counters.increment(anyString())).thenReturn(61L);
        var request = new MockHttpServletRequest("GET", "/v1/public/availability");
        request.setRemoteAddr("10.2.2.2");

        assertThatThrownBy(() -> limits.preHandle(request, new MockHttpServletResponse(), ""))
                .isInstanceOfSatisfying(
                        ApiProblem.class,
                        problem -> assertThat(problem.problem()).isEqualTo(Problem.RATE_LIMITED));
        verify(counters).increment(org.mockito.ArgumentMatchers.contains("requests:ip:10.2.2.2"));
    }

    @Test
    void vitalsAreCountedPerAddressApartFromEverythingElse() {
        when(counters.increment(anyString())).thenReturn(31L);
        var request = new MockHttpServletRequest("POST", "/v1/vitals");
        request.setRemoteAddr("10.3.3.3");
        request.setAttribute(
                org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/v1/vitals");

        assertThatThrownBy(() -> limits.preHandle(request, new MockHttpServletResponse(), ""))
                .isInstanceOfSatisfying(
                        ApiProblem.class,
                        problem -> assertThat(problem.detail()).contains("More than 30 requests in a minute"));
        verify(counters).increment(org.mockito.ArgumentMatchers.contains("vitals:ip:10.3.3.3"));
        verify(counters, never()).increment(org.mockito.ArgumentMatchers.contains("requests:"));
    }

    /** Messages to support (ADR 0037): 5 an hour from one address, a new ticket or a reply alike. */
    @Test
    void aSixthMessageToSupportInAnHourIsRefused() {
        var request = new MockHttpServletRequest("POST", "/v1/support/tickets");
        request.setAttribute(
                org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/v1/support/tickets");
        request.setRemoteAddr("10.1.1.2");
        when(counters.increment(anyString()))
                .thenAnswer(call -> call.getArgument(0, String.class).startsWith("limits:support:") ? 6L : 1L);

        assertThatThrownBy(() -> limits.preHandle(request, new MockHttpServletResponse(), ""))
                .isInstanceOfSatisfying(
                        ApiProblem.class,
                        problem -> assertThat(problem.problem()).isEqualTo(Problem.RATE_LIMITED));
        verify(counters).increment(org.mockito.ArgumentMatchers.startsWith("limits:support:ip:10.1.1.2:"));
    }
}
