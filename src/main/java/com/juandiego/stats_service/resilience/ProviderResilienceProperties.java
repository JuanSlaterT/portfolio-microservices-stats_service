package com.juandiego.stats_service.resilience;

import java.time.Duration;

public class ProviderResilienceProperties {

    private Duration connectTimeout = Duration.ofSeconds(2);
    private Duration readTimeout = Duration.ofSeconds(5);
    private RetrySettings retry = new RetrySettings();
    private CircuitBreakerSettings circuitBreaker = new CircuitBreakerSettings();

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public RetrySettings getRetry() {
        return retry;
    }

    public void setRetry(RetrySettings retry) {
        this.retry = retry;
    }

    public CircuitBreakerSettings getCircuitBreaker() {
        return circuitBreaker;
    }

    public void setCircuitBreaker(CircuitBreakerSettings circuitBreaker) {
        this.circuitBreaker = circuitBreaker;
    }

    public void validate() {
        requirePositive(connectTimeout, "connect-timeout");
        requirePositive(readTimeout, "read-timeout");
        if (retry == null) {
            throw new IllegalArgumentException("retry configuration is required");
        }
        retry.validate();
        if (circuitBreaker == null) {
            throw new IllegalArgumentException("circuit-breaker configuration is required");
        }
        circuitBreaker.validate();
    }

    private static void requirePositive(Duration duration, String name) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be greater than zero");
        }
    }

    public static class RetrySettings {

        private int maxAttempts = 2;
        private Duration initialDelay = Duration.ofMillis(200);
        private double multiplier = 2.0;
        private double jitter = 0.5;

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public Duration getInitialDelay() {
            return initialDelay;
        }

        public void setInitialDelay(Duration initialDelay) {
            this.initialDelay = initialDelay;
        }

        public double getMultiplier() {
            return multiplier;
        }

        public void setMultiplier(double multiplier) {
            this.multiplier = multiplier;
        }

        public double getJitter() {
            return jitter;
        }

        public void setJitter(double jitter) {
            this.jitter = jitter;
        }

        private void validate() {
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("retry.max-attempts must be at least one");
            }
            if (initialDelay == null || initialDelay.isNegative()) {
                throw new IllegalArgumentException("retry.initial-delay cannot be negative");
            }
            if (multiplier < 1.0) {
                throw new IllegalArgumentException("retry.multiplier must be at least one");
            }
            if (jitter < 0.0 || jitter > 1.0) {
                throw new IllegalArgumentException("retry.jitter must be between zero and one");
            }
        }
    }

    public static class CircuitBreakerSettings {

        private int slidingWindowSize = 10;
        private int minimumNumberOfCalls = 5;
        private float failureRateThreshold = 50.0f;
        private Duration openStateDuration = Duration.ofSeconds(30);
        private int halfOpenPermittedCalls = 2;

        public int getSlidingWindowSize() {
            return slidingWindowSize;
        }

        public void setSlidingWindowSize(int slidingWindowSize) {
            this.slidingWindowSize = slidingWindowSize;
        }

        public int getMinimumNumberOfCalls() {
            return minimumNumberOfCalls;
        }

        public void setMinimumNumberOfCalls(int minimumNumberOfCalls) {
            this.minimumNumberOfCalls = minimumNumberOfCalls;
        }

        public float getFailureRateThreshold() {
            return failureRateThreshold;
        }

        public void setFailureRateThreshold(float failureRateThreshold) {
            this.failureRateThreshold = failureRateThreshold;
        }

        public Duration getOpenStateDuration() {
            return openStateDuration;
        }

        public void setOpenStateDuration(Duration openStateDuration) {
            this.openStateDuration = openStateDuration;
        }

        public int getHalfOpenPermittedCalls() {
            return halfOpenPermittedCalls;
        }

        public void setHalfOpenPermittedCalls(int halfOpenPermittedCalls) {
            this.halfOpenPermittedCalls = halfOpenPermittedCalls;
        }

        private void validate() {
            if (slidingWindowSize < 1) {
                throw new IllegalArgumentException(
                        "circuit-breaker.sliding-window-size must be at least one");
            }
            if (minimumNumberOfCalls < 1 || minimumNumberOfCalls > slidingWindowSize) {
                throw new IllegalArgumentException(
                        "circuit-breaker.minimum-number-of-calls must be between one and the window size");
            }
            if (failureRateThreshold <= 0.0f || failureRateThreshold > 100.0f) {
                throw new IllegalArgumentException(
                        "circuit-breaker.failure-rate-threshold must be greater than zero and at most 100");
            }
            requirePositive(openStateDuration, "circuit-breaker.open-state-duration");
            if (halfOpenPermittedCalls < 1) {
                throw new IllegalArgumentException(
                        "circuit-breaker.half-open-permitted-calls must be at least one");
            }
        }
    }
}
