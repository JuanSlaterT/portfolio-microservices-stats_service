package com.juandiego.stats_service.resilience;

import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.juandiego.stats_service.exceptions.ProviderFailureType;
import com.juandiego.stats_service.exceptions.ProviderServiceException;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;

public class ProviderResiliencePolicy {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProviderResiliencePolicy.class);

    private final String provider;
    private final Retry retry;
    private final CircuitBreaker circuitBreaker;

    public ProviderResiliencePolicy(
            String provider,
            ProviderResilienceProperties properties) {
        properties.validate();
        this.provider = provider;
        this.retry = createRetry(provider, properties.getRetry());
        this.circuitBreaker = createCircuitBreaker(provider, properties.getCircuitBreaker());
        registerEventLogging();
    }

    public <T> T execute(Supplier<T> supplier) {
        Supplier<T> retriedSupplier = Retry.decorateSupplier(retry, supplier);
        return CircuitBreaker.decorateSupplier(circuitBreaker, retriedSupplier).get();
    }

    public String getCircuitState() {
        return circuitBreaker.getState().name();
    }

    private Retry createRetry(
            String provider,
            ProviderResilienceProperties.RetrySettings settings) {
        IntervalFunction intervalFunction = IntervalFunction.ofExponentialRandomBackoff(
                settings.getInitialDelay(),
                settings.getMultiplier(),
                settings.getJitter());
        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(settings.getMaxAttempts())
                .intervalFunction(intervalFunction)
                .retryOnException(this::isRetryable)
                .build();
        return Retry.of(provider, retryConfig);
    }

    private CircuitBreaker createCircuitBreaker(
            String provider,
            ProviderResilienceProperties.CircuitBreakerSettings settings) {
        CircuitBreakerConfig circuitBreakerConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.getSlidingWindowSize())
                .minimumNumberOfCalls(settings.getMinimumNumberOfCalls())
                .failureRateThreshold(settings.getFailureRateThreshold())
                .waitDurationInOpenState(settings.getOpenStateDuration())
                .permittedNumberOfCallsInHalfOpenState(settings.getHalfOpenPermittedCalls())
                .recordException(exception -> exception instanceof ProviderServiceException)
                .build();
        return CircuitBreaker.of(provider, circuitBreakerConfig);
    }

    private boolean isRetryable(Throwable exception) {
        if (!(exception instanceof ProviderServiceException providerException)) {
            return false;
        }
        return switch (providerException.getFailureType()) {
            case TIMEOUT, UNAVAILABLE -> true;
            case UPSTREAM_ERROR -> isRetryableStatus(providerException.getUpstreamStatus());
            case INVALID_RESPONSE, CIRCUIT_OPEN -> false;
        };
    }

    private boolean isRetryableStatus(Integer status) {
        return status != null && (status == 408 || status >= 500);
    }

    private void registerEventLogging() {
        retry.getEventPublisher().onRetry(event -> {
            ProviderServiceException exception = event.getLastThrowable() instanceof ProviderServiceException failure
                    ? failure
                    : null;
            LOGGER.atWarn()
                    .addKeyValue("event", "provider.retry_scheduled")
                    .addKeyValue("provider", provider)
                    .addKeyValue("operation", exception == null ? "unknown" : exception.getOperation())
                    .addKeyValue("error_code", exception == null
                            ? "UNKNOWN"
                            : exception.getFailureType().getCode())
                    .addKeyValue("upstream_status", exception == null
                            ? null
                            : exception.getUpstreamStatus())
                    .addKeyValue("retry_attempt", event.getNumberOfRetryAttempts())
                    .addKeyValue("wait_duration_ms", event.getWaitInterval().toMillis())
                    .log("External provider request will be retried");
        });

        circuitBreaker.getEventPublisher().onStateTransition(event -> LOGGER.atWarn()
                .addKeyValue("event", "provider.circuit_state_changed")
                .addKeyValue("provider", provider)
                .addKeyValue("from_state", event.getStateTransition().getFromState())
                .addKeyValue("to_state", event.getStateTransition().getToState())
                .log("External provider circuit breaker changed state"));
    }
}
