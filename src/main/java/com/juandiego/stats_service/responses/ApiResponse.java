package com.juandiego.stats_service.responses;

public record ApiResponse<T>(
        int statusCode,
        String message,
        T data
) {
}