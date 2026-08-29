package com.juandiego.stats_service.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.juandiego.stats_service.exceptions.GlobalExceptionHandler;
import com.juandiego.stats_service.exceptions.HenrikDevServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;
import com.juandiego.stats_service.filters.CorrelationIdFilter;
import com.juandiego.stats_service.filters.HttpRequestLoggingFilter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class HttpRequestLoggingTests {

    private MockMvc mockMvc;
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        logger = (Logger) LoggerFactory.getLogger(HttpRequestLogger.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        mockMvc = MockMvcBuilders
                .standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(
                        new CorrelationIdFilter(),
                        new HttpRequestLoggingFilter(new HttpRequestLogger()))
                .build();
    }

    @AfterEach
    void cleanUp() {
        logger.detachAppender(appender);
        appender.stop();
        MDC.clear();
    }

    @Test
    void logsSuccessfulRequestsExactlyOnce() throws Exception {
        mockMvc.perform(get("/success")
                        .header(CorrelationIdFilter.HEADER_NAME, "correlation-123"))
                .andExpect(status().isOk());

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getMDCPropertyMap())
                    .containsEntry(CorrelationIdFilter.MDC_KEY, "correlation-123");
            assertThat(fields(event))
                    .containsEntry("event", HttpRequestLogger.EVENT_NAME)
                    .containsEntry("http_method", "GET")
                    .containsEntry("path", "/success")
                    .containsEntry("route", "/success")
                    .containsEntry("http_status", 200)
                    .containsEntry("outcome", "success")
                    .containsKey("duration_ms")
                    .doesNotContainKey("error_code");
        });
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void logsUnknownRoutesExactlyOnceWithAResourceNotFoundCode() throws Exception {
        mockMvc.perform(get("/unknown-route"))
                .andExpect(status().isNotFound());

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(fields(event))
                    .containsEntry("event", HttpRequestLogger.EVENT_NAME)
                    .containsEntry("path", "/unknown-route")
                    .containsEntry("http_status", 404)
                    .containsEntry("outcome", "client_error")
                    .containsEntry("error_code", "RESOURCE_NOT_FOUND");
        });
    }

    @Test
    void logsProviderFailuresExactlyOnceWithOperationalContext() throws Exception {
        mockMvc.perform(get("/provider-failure"))
                .andExpect(status().isBadGateway());

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(fields(event))
                    .containsEntry("event", HttpRequestLogger.EVENT_NAME)
                    .containsEntry("http_status", 502)
                    .containsEntry("outcome", "server_error")
                    .containsEntry("error_code", "PROVIDER_UPSTREAM_ERROR")
                    .containsEntry("provider", "henrikdev")
                    .containsEntry("operation", "getMmr")
                    .containsEntry("upstream_status", 429)
                    .containsEntry(
                            "exception_type",
                            HenrikDevServiceUnavailableException.class.getName())
                    .containsEntry("root_cause_type", IllegalStateException.class.getName());
        });
    }

    @Test
    void logsUnexpectedFailuresExactlyOnceWithoutLeakingTheMessageAsAField() throws Exception {
        mockMvc.perform(get("/unexpected-failure"))
                .andExpect(status().isInternalServerError());

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(fields(event))
                    .containsEntry("event", HttpRequestLogger.EVENT_NAME)
                    .containsEntry("http_status", 500)
                    .containsEntry("outcome", "server_error")
                    .containsEntry("error_code", "INTERNAL_ERROR")
                    .containsEntry("exception_type", IllegalStateException.class.getName())
                    .doesNotContainKey("message");
        });
    }

    @RestController
    static class TestController {

        @GetMapping("/success")
        Map<String, String> success() {
            return Map.of("status", "ok");
        }

        @GetMapping(value = "/provider-failure", produces = MediaType.APPLICATION_JSON_VALUE)
        void providerFailure() {
            throw new HenrikDevServiceUnavailableException(
                    "getMmr",
                    ProviderFailureType.UPSTREAM_ERROR,
                    429,
                    "HenrikDev returned an error response",
                    new IllegalStateException("test provider failure"));
        }

        @GetMapping("/unexpected-failure")
        void unexpectedFailure() {
            throw new IllegalStateException("sensitive detail");
        }
    }

    private Map<String, Object> fields(ILoggingEvent event) {
        return event.getKeyValuePairs().stream()
                .collect(Collectors.toMap(pair -> pair.key, pair -> pair.value));
    }
}
