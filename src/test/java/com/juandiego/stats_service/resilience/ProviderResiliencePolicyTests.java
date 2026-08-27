package com.juandiego.stats_service.resilience;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.juandiego.stats_service.exceptions.OPGGServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProviderResiliencePolicyTests {

    @Test
    void retriesTransientProviderFailuresOnce() {
        ProviderResilienceProperties properties = testProperties();
        ProviderResiliencePolicy policy = new ProviderResiliencePolicy("opgg", properties);
        AtomicInteger attempts = new AtomicInteger();

        String result = policy.execute(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw providerFailure(ProviderFailureType.UPSTREAM_ERROR, 503);
            }
            return "ok";
        });

        assertEquals("ok", result);
        assertEquals(2, attempts.get());
    }

    @Test
    void doesNotRetryRateLimitResponsesWithoutRetryAfterSupport() {
        ProviderResilienceProperties properties = testProperties();
        ProviderResiliencePolicy policy = new ProviderResiliencePolicy("opgg", properties);
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(OPGGServiceUnavailableException.class, () -> policy.execute(() -> {
            attempts.incrementAndGet();
            throw providerFailure(ProviderFailureType.UPSTREAM_ERROR, 429);
        }));

        assertEquals(1, attempts.get());
    }

    @Test
    void opensTheCircuitAfterTheConfiguredFailureThreshold() {
        ProviderResilienceProperties properties = testProperties();
        properties.getRetry().setMaxAttempts(1);
        properties.getCircuitBreaker().setSlidingWindowSize(2);
        properties.getCircuitBreaker().setMinimumNumberOfCalls(2);
        properties.getCircuitBreaker().setFailureRateThreshold(50.0f);
        properties.getCircuitBreaker().setOpenStateDuration(Duration.ofMinutes(1));
        ProviderResiliencePolicy policy = new ProviderResiliencePolicy("opgg", properties);
        AtomicInteger providerCalls = new AtomicInteger();

        for (int call = 0; call < 2; call++) {
            assertThrows(OPGGServiceUnavailableException.class, () -> policy.execute(() -> {
                providerCalls.incrementAndGet();
                throw providerFailure(ProviderFailureType.UNAVAILABLE, null);
            }));
        }

        assertEquals("OPEN", policy.getCircuitState());
        assertThrows(CallNotPermittedException.class, () -> policy.execute(() -> {
            providerCalls.incrementAndGet();
            return "unexpected";
        }));
        assertEquals(2, providerCalls.get());
    }

    private ProviderResilienceProperties testProperties() {
        ProviderResilienceProperties properties = new ProviderResilienceProperties();
        properties.getRetry().setInitialDelay(Duration.ofMillis(1));
        return properties;
    }

    private OPGGServiceUnavailableException providerFailure(
            ProviderFailureType failureType,
            Integer upstreamStatus) {
        return new OPGGServiceUnavailableException(
                "getSummonerProfile",
                failureType,
                upstreamStatus,
                "OP.GG provider failure",
                null);
    }
}
