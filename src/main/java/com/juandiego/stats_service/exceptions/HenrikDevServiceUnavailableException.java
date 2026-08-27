package com.juandiego.stats_service.exceptions;

public class HenrikDevServiceUnavailableException extends ProviderServiceException {

    private static final String PROVIDER = "henrikdev";

    public HenrikDevServiceUnavailableException(String message, Throwable cause) {
        this("unknown", ProviderFailureType.UNAVAILABLE, null, message, cause);
    }

    public HenrikDevServiceUnavailableException(
            String operation,
            ProviderFailureType failureType,
            Integer upstreamStatus,
            String message,
            Throwable cause) {
        super(PROVIDER, operation, failureType, upstreamStatus, message, cause);
    }
}
