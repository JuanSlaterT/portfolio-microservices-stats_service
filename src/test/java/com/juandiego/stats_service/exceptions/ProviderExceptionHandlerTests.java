package com.juandiego.stats_service.exceptions;

import com.juandiego.stats_service.filters.CorrelationIdFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProviderExceptionHandlerTests {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new FailingProviderController())
                .setControllerAdvice(new ProviderExceptionHandler())
                .addFilters(new CorrelationIdFilter())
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

    @RestController
    static class FailingProviderController {

        @GetMapping(value = "/provider-failure", produces = MediaType.APPLICATION_JSON_VALUE)
        void fail() {
            throw new HenrikDevServiceUnavailableException(
                    "getMmr",
                    ProviderFailureType.UPSTREAM_ERROR,
                    429,
                    "HenrikDev returned an error response",
                    new IllegalStateException("test provider failure")
            );
        }
    }
}
