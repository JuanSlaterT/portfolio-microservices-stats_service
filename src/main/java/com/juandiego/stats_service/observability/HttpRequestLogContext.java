package com.juandiego.stats_service.observability;

import com.juandiego.stats_service.exceptions.ProviderServiceException;

import jakarta.servlet.http.HttpServletRequest;

public record HttpRequestLogContext(
        String errorCode,
        Throwable exception,
        String provider,
        String operation,
        Integer upstreamStatus) {

    private static final String REQUEST_ATTRIBUTE =
            HttpRequestLogContext.class.getName() + ".context";

    public static HttpRequestLogContext forProvider(ProviderServiceException exception) {
        return new HttpRequestLogContext(
                exception.getFailureType().getCode(),
                exception,
                exception.getProvider(),
                exception.getOperation(),
                exception.getUpstreamStatus());
    }

    public static HttpRequestLogContext forError(String errorCode, Throwable exception) {
        return new HttpRequestLogContext(errorCode, exception, null, null, null);
    }

    public static void attach(HttpServletRequest request, HttpRequestLogContext context) {
        request.setAttribute(REQUEST_ATTRIBUTE, context);
    }

    public static HttpRequestLogContext from(HttpServletRequest request) {
        Object context = request.getAttribute(REQUEST_ATTRIBUTE);
        return context instanceof HttpRequestLogContext requestLogContext
                ? requestLogContext
                : null;
    }
}
