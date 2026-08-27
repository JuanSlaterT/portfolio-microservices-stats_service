package com.juandiego.stats_service.responses;

import java.time.Instant;

public record ApiErrorResponse(
        Instant timestamp,
        int status,
        String error,
        String code,
        String message,
        String provider,
        String operation,
        Integer upstreamStatus,
        String path,
        String correlationId) {
}
