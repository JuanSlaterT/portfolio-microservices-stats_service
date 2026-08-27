package com.juandiego.stats_service.clients;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.juandiego.stats_service.exceptions.OPGGServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;
import com.juandiego.stats_service.resilience.ProviderResiliencePolicy;
import com.juandiego.stats_service.resilience.ProviderResilienceProperties;

class OPGGClientTests {

    @Test
    void mapsUpstreamHttpErrorsToTheProviderContract() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ProviderResilienceProperties properties = new ProviderResilienceProperties();
        OPGGClient client = new OPGGClient(
                builder.baseUrl("https://opgg.example/rpc").build(),
                new ProviderResiliencePolicy("opgg", properties));

        server.expect(times(2), requestTo("https://opgg.example/rpc"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        OPGGServiceUnavailableException exception = assertThrows(
                OPGGServiceUnavailableException.class,
                () -> client.getSummonerProfile("LAN", "Jennly1510", "LAN"));

        assertEquals("opgg", exception.getProvider());
        assertEquals("getSummonerProfile", exception.getOperation());
        assertEquals(ProviderFailureType.UPSTREAM_ERROR, exception.getFailureType());
        assertEquals(502, exception.getUpstreamStatus());
        server.verify();
    }

    @Test
    void mapsAnOpenCircuitWithoutCallingTheProviderAgain() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ProviderResilienceProperties properties = new ProviderResilienceProperties();
        properties.getRetry().setMaxAttempts(1);
        properties.getCircuitBreaker().setSlidingWindowSize(2);
        properties.getCircuitBreaker().setMinimumNumberOfCalls(2);
        OPGGClient client = new OPGGClient(
                builder.baseUrl("https://opgg.example/rpc").build(),
                new ProviderResiliencePolicy("opgg", properties));

        server.expect(times(2), requestTo("https://opgg.example/rpc"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        for (int call = 0; call < 2; call++) {
            OPGGServiceUnavailableException providerFailure = assertThrows(
                    OPGGServiceUnavailableException.class,
                    () -> client.getSummonerProfile("LAN", "Jennly1510", "LAN"));
            assertEquals(ProviderFailureType.UPSTREAM_ERROR, providerFailure.getFailureType());
        }

        OPGGServiceUnavailableException circuitFailure = assertThrows(
                OPGGServiceUnavailableException.class,
                () -> client.getSummonerProfile("LAN", "Jennly1510", "LAN"));
        assertEquals(ProviderFailureType.CIRCUIT_OPEN, circuitFailure.getFailureType());
        server.verify();
    }
}
