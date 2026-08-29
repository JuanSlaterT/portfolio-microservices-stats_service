package com.juandiego.stats_service.exceptions;

import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.juandiego.stats_service.filters.CorrelationIdFilter;
import com.juandiego.stats_service.filters.HttpRequestLoggingFilter;
import com.juandiego.stats_service.observability.HttpRequestLogger;

class GlobalExceptionHandlerTests {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(
                        new CorrelationIdFilter(),
                        new HttpRequestLoggingFilter(new HttpRequestLogger()))
                .build();
    }

    @Test
    void returnsTheProviderErrorContractWithTheRequestCorrelationId() throws Exception {
        mockMvc.perform(get("/provider-failure")
                        .header(CorrelationIdFilter.HEADER_NAME, "correlation-123"))
                .andExpect(status().isBadGateway())
                .andExpect(header().string(CorrelationIdFilter.HEADER_NAME, "correlation-123"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.error").value("Bad Gateway"))
                .andExpect(jsonPath("$.code").value("PROVIDER_UPSTREAM_ERROR"))
                .andExpect(jsonPath("$.message").value("HenrikDev returned an error response"))
                .andExpect(jsonPath("$.provider").value("henrikdev"))
                .andExpect(jsonPath("$.operation").value("getMmr"))
                .andExpect(jsonPath("$.upstreamStatus").value(429))
                .andExpect(jsonPath("$.path").value("/provider-failure"))
                .andExpect(jsonPath("$.correlationId").value("correlation-123"));
    }

    @Test
    void replacesUnsafeCorrelationIds() throws Exception {
        mockMvc.perform(get("/provider-failure")
                        .header(CorrelationIdFilter.HEADER_NAME, "unsafe correlation id"))
                .andExpect(status().isBadGateway())
                .andExpect(header().string(
                        CorrelationIdFilter.HEADER_NAME,
                        not("unsafe correlation id")))
                .andExpect(jsonPath("$.correlationId").value(not("unsafe correlation id")));
    }

    @Test
    void mapsFrameworkClientErrorsToTheStableContract() throws Exception {
        mockMvc.perform(get("/invalid-request"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("Invalid request"));
    }

    @Test
    void mapsNotFoundFrameworkErrorsToTheStableContract() throws Exception {
        mockMvc.perform(get("/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Requested resource was not found"));
    }

    @Test
    void hidesUnexpectedFailureDetails() throws Exception {
        mockMvc.perform(get("/unexpected-failure"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred"))
                .andExpect(jsonPath("$.message").value(not("sensitive detail")));
    }

    @RestController
    static class TestController {

        @GetMapping(value = "/provider-failure", produces = MediaType.APPLICATION_JSON_VALUE)
        void providerFailure() {
            throw new HenrikDevServiceUnavailableException(
                    "getMmr",
                    ProviderFailureType.UPSTREAM_ERROR,
                    429,
                    "HenrikDev returned an error response",
                    new IllegalStateException("test provider failure"));
        }

        @GetMapping("/invalid-request")
        void invalidRequest() {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsafe detail");
        }

        @GetMapping("/not-found")
        void notFound() {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unsafe detail");
        }

        @GetMapping("/unexpected-failure")
        void unexpectedFailure() {
            throw new IllegalStateException("sensitive detail");
        }
    }
}
