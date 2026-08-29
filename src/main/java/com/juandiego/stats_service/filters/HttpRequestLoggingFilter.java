package com.juandiego.stats_service.filters;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.juandiego.stats_service.observability.HttpRequestLogContext;
import com.juandiego.stats_service.observability.HttpRequestLogger;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class HttpRequestLoggingFilter extends OncePerRequestFilter {

    private final HttpRequestLogger requestLogger;

    public HttpRequestLoggingFilter(HttpRequestLogger requestLogger) {
        this.requestLogger = requestLogger;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {
        long startedAt = System.nanoTime();
        Throwable unhandledFailure = null;

        try {
            filterChain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException exception) {
            unhandledFailure = exception;
            throw exception;
        } catch (Error error) {
            unhandledFailure = error;
            throw error;
        } finally {
            HttpRequestLogContext context = HttpRequestLogContext.from(request);
            if (context == null && unhandledFailure != null) {
                context = HttpRequestLogContext.forError("INTERNAL_ERROR", unhandledFailure);
            }
            int status = unhandledFailure == null
                    ? response.getStatus()
                    : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            requestLogger.log(request, status, startedAt, context);
        }
    }
}
