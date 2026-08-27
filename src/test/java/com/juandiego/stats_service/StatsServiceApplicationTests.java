package com.juandiego.stats_service;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;

import com.juandiego.stats_service.resilience.ProviderResilienceProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(
        classes = StatsServiceApplication.class,
        properties = {
                "services.opgg.url=https://opgg.invalid",
                "services.henrikdev.url=https://henrikdev.invalid",
                "services.henrikdev.api-key=test-value"
        }
)
class StatsServiceApplicationTests {

    @Autowired
    @Qualifier("opggResilienceProperties")
    private ProviderResilienceProperties opggProperties;

    @Autowired
    @Qualifier("henrikDevResilienceProperties")
    private ProviderResilienceProperties henrikDevProperties;

    @Test
    void contextLoadsWithProviderResilienceConfiguration() {
        assertEquals(Duration.ofSeconds(2), opggProperties.getConnectTimeout());
        assertEquals(Duration.ofSeconds(8), opggProperties.getReadTimeout());
        assertEquals(Duration.ofSeconds(2), henrikDevProperties.getConnectTimeout());
        assertEquals(Duration.ofSeconds(5), henrikDevProperties.getReadTimeout());
        assertEquals(2, opggProperties.getRetry().getMaxAttempts());
        assertEquals(5, henrikDevProperties.getCircuitBreaker().getMinimumNumberOfCalls());
    }
}
