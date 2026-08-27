package com.juandiego.stats_service.exceptions;

public abstract class ProviderServiceException extends RuntimeException {

    private final String provider;
    private final String operation;
    private final ProviderFailureType failureType;
    private final Integer upstreamStatus;

    protected ProviderServiceException(
            String provider,
            String operation,
            ProviderFailureType failureType,
            Integer upstreamStatus,
            String message,
            Throwable cause) {
        super(message, cause);
        this.provider = provider;
        this.operation = operation;
        this.failureType = failureType;
        this.upstreamStatus = upstreamStatus;
    }

    public String getProvider() {
        return provider;
    }

    public String getOperation() {
        return operation;
    }

    public ProviderFailureType getFailureType() {
        return failureType;
    }

    public Integer getUpstreamStatus() {
        return upstreamStatus;
    }
}
