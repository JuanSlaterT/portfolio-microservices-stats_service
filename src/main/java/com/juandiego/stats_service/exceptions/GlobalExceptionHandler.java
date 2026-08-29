package com.juandiego.stats_service.exceptions;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.juandiego.stats_service.filters.CorrelationIdFilter;
import com.juandiego.stats_service.observability.HttpRequestLogContext;
import com.juandiego.stats_service.responses.ApiErrorResponse;

import jakarta.servlet.http.HttpServletRequest;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String RESOURCE_NOT_FOUND = "RESOURCE_NOT_FOUND";
    private static final String INVALID_REQUEST = "INVALID_REQUEST";
    private static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    @ExceptionHandler(ProviderServiceException.class)
    public ResponseEntity<ApiErrorResponse> handleProviderFailure(
            ProviderServiceException exception,
            HttpServletRequest request) {
        ProviderFailureType failureType = exception.getFailureType();
        HttpRequestLogContext.attach(request, HttpRequestLogContext.forProvider(exception));

        return errorResponse(
                failureType.getHttpStatus(),
                failureType.getCode(),
                exception.getMessage(),
                exception.getProvider(),
                exception.getOperation(),
                exception.getUpstreamStatus(),
                request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpectedFailure(
            Exception exception,
            HttpServletRequest request) {
        if (exception instanceof ErrorResponse frameworkError
                && frameworkError.getStatusCode().is4xxClientError()) {
            HttpStatus status = HttpStatus.valueOf(frameworkError.getStatusCode().value());
            String code = status == HttpStatus.NOT_FOUND
                    ? RESOURCE_NOT_FOUND
                    : INVALID_REQUEST;
            String message = status == HttpStatus.NOT_FOUND
                    ? "Requested resource was not found"
                    : "Invalid request";
            HttpRequestLogContext.attach(
                    request,
                    HttpRequestLogContext.forError(code, exception));
            return errorResponse(status, code, message, null, null, null, request);
        }

        HttpRequestLogContext.attach(
                request,
                HttpRequestLogContext.forError(INTERNAL_ERROR, exception));
        return errorResponse(
                HttpStatus.INTERNAL_SERVER_ERROR,
                INTERNAL_ERROR,
                "An unexpected error occurred",
                null,
                null,
                null,
                request);
    }

    private ResponseEntity<ApiErrorResponse> errorResponse(
            HttpStatus status,
            String code,
            String message,
            String provider,
            String operation,
            Integer upstreamStatus,
            HttpServletRequest request) {
        String correlationId = getCorrelationId(request);
        ApiErrorResponse response = new ApiErrorResponse(
                Instant.now(),
                status.value(),
                status.getReasonPhrase(),
                code,
                message,
                provider,
                operation,
                upstreamStatus,
                request.getRequestURI(),
                correlationId);

        return ResponseEntity.status(status)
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
