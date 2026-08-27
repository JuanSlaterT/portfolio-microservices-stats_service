package com.juandiego.stats_service.exceptions;

public class OPGGServiceUnavailableException extends ProviderServiceException {

    private static final String PROVIDER = "opgg";

    public OPGGServiceUnavailableException(String message, Throwable cause) {
        this("unknown", ProviderFailureType.UNAVAILABLE, null, message, cause);
    }

    public OPGGServiceUnavailableException(
            String operation,
            ProviderFailureType failureType,
            Integer upstreamStatus,
            String message,
            Throwable cause) {
        super(PROVIDER, operation, failureType, upstreamStatus, message, cause);
    }
}
