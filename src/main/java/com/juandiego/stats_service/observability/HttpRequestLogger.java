package com.juandiego.stats_service.observability;

import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerMapping;

import jakarta.servlet.http.HttpServletRequest;

@Component
public class HttpRequestLogger {

    public static final String EVENT_NAME = "http.request_completed";

    private static final Logger LOGGER = LoggerFactory.getLogger(HttpRequestLogger.class);

    public void log(
            HttpServletRequest request,
            int status,
            long startedAtNanos,
            HttpRequestLogContext context) {
        LoggingEventBuilder event = eventAtAppropriateLevel(status)
                .addKeyValue("event", EVENT_NAME)
                .addKeyValue("http_method", request.getMethod())
                .addKeyValue("path", request.getRequestURI())
                .addKeyValue("http_status", status)
                .addKeyValue("outcome", outcome(status))
                .addKeyValue(
                        "duration_ms",
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos));

        addRoute(event, request);
        addErrorContext(event, status, context);

        event.log("HTTP request completed");
    }

    private LoggingEventBuilder eventAtAppropriateLevel(int status) {
        if (status >= HttpStatus.INTERNAL_SERVER_ERROR.value()) {
            return LOGGER.atError();
        }
        return LOGGER.atInfo();
    }

    private String outcome(int status) {
        if (status >= 500) {
            return "server_error";
        }
        if (status >= 400) {
            return "client_error";
        }
        if (status >= 300) {
            return "redirection";
        }
        if (status >= 200) {
            return "success";
        }
        return "informational";
    }

    private void addRoute(LoggingEventBuilder event, HttpServletRequest request) {
        Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (route != null) {
            event.addKeyValue("route", route.toString());
        }
    }

    private void addErrorContext(
            LoggingEventBuilder event,
            int status,
            HttpRequestLogContext context) {
        if (status < 400) {
            return;
        }

        String errorCode = context == null || context.errorCode() == null
                ? defaultErrorCode(status)
                : context.errorCode();
        event.addKeyValue("error_code", errorCode);

        if (context == null) {
            return;
        }

        addIfPresent(event, "provider", context.provider());
        addIfPresent(event, "operation", context.operation());
        addIfPresent(event, "upstream_status", context.upstreamStatus());

        if (context.exception() != null) {
            event.addKeyValue(
                    "exception_type",
                    context.exception().getClass().getName());
            event.addKeyValue("root_cause_type", rootCauseType(context.exception()));
            if (status >= 500) {
                event.setCause(context.exception());
            }
        }
    }

    private String defaultErrorCode(int status) {
        if (status == HttpStatus.NOT_FOUND.value()) {
            return "RESOURCE_NOT_FOUND";
        }
        if (status >= 500) {
            return "INTERNAL_ERROR";
        }
        return "INVALID_REQUEST";
    }

    private String rootCauseType(Throwable exception) {
        Throwable current = exception;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getClass().getName();
    }

    private void addIfPresent(LoggingEventBuilder event, String key, Object value) {
        if (value != null) {
            event.addKeyValue(key, value);
        }
    }
}
