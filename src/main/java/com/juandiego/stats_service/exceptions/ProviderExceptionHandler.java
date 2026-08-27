package com.juandiego.stats_service.exceptions;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.juandiego.stats_service.filters.CorrelationIdFilter;
import com.juandiego.stats_service.responses.ApiErrorResponse;

import jakarta.servlet.http.HttpServletRequest;

@RestControllerAdvice
public class ProviderExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProviderExceptionHandler.class);

    @ExceptionHandler(ProviderServiceException.class)
    public ResponseEntity<ApiErrorResponse> handleProviderFailure(
            ProviderServiceException exception,
            HttpServletRequest request) {
        ProviderFailureType failureType = exception.getFailureType();
        int status = failureType.getHttpStatus().value();
        String correlationId = getCorrelationId(request);

        LOGGER.atWarn()
                .addKeyValue("event", "provider.error_response")
                .addKeyValue("provider", exception.getProvider())
                .addKeyValue("operation", exception.getOperation())
                .addKeyValue("error_code", failureType.getCode())
                .addKeyValue("upstream_status", exception.getUpstreamStatus())
                .addKeyValue("http_status", status)
                .addKeyValue("correlation_id", correlationId)
                .addKeyValue("exception_type", exception.getClass().getName())
                .log("Provider failure mapped to API error response");

        ApiErrorResponse response = new ApiErrorResponse(
                Instant.now(),
                status,
                failureType.getHttpStatus().getReasonPhrase(),
                failureType.getCode(),
                exception.getMessage(),
                exception.getProvider(),
                exception.getOperation(),
                exception.getUpstreamStatus(),
                request.getRequestURI(),
                correlationId);

        return ResponseEntity.status(failureType.getHttpStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .header(CorrelationIdFilter.HEADER_NAME, correlationId)
                .body(response);
    }

    private String getCorrelationId(HttpServletRequest request) {
        Object attribute = request.getAttribute(CorrelationIdFilter.REQUEST_ATTRIBUTE);
        if (attribute instanceof String correlationId && !correlationId.isBlank()) {
            return correlationId;
        }
        return UUID.randomUUID().toString();
    }
}
