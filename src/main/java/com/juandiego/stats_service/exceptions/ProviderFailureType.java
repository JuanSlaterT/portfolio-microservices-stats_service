package com.juandiego.stats_service.exceptions;

import org.springframework.http.HttpStatus;

public enum ProviderFailureType {
    UNAVAILABLE("PROVIDER_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE),
    TIMEOUT("PROVIDER_TIMEOUT", HttpStatus.GATEWAY_TIMEOUT),
    CIRCUIT_OPEN("PROVIDER_CIRCUIT_OPEN", HttpStatus.SERVICE_UNAVAILABLE),
    UPSTREAM_ERROR("PROVIDER_UPSTREAM_ERROR", HttpStatus.BAD_GATEWAY),
    INVALID_RESPONSE("PROVIDER_INVALID_RESPONSE", HttpStatus.BAD_GATEWAY);

    private final String code;
    private final HttpStatus httpStatus;

    ProviderFailureType(String code, HttpStatus httpStatus) {
        this.code = code;
        this.httpStatus = httpStatus;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }
}
