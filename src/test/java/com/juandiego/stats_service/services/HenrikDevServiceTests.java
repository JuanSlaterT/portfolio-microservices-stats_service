package com.juandiego.stats_service.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import com.juandiego.stats_service.clients.HenrikDevClient;
import com.juandiego.stats_service.responses.HenrikDevMatchStats;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class HenrikDevServiceTests {

    private static final String PUUID = "efcb381a-3b07-5ae0-b69c-6d4007f45b80";

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private HenrikDevClient henrikDevClient;
    private HenrikDevService henrikDevService;

    @BeforeEach
    void setUp() {
        henrikDevClient = mock(HenrikDevClient.class);
        henrikDevService = new HenrikDevService(jsonMapper, henrikDevClient);
    }

    @Test
    void aggregatesPlayerStatsFromCompetitiveMatches() throws Exception {
        AtomicReference<String> asyncCorrelationId = new AtomicReference<>();
        JsonNode accountResponse = jsonMapper.readTree("""
                {
                  "status": 200,
                  "data": {
                    "puuid": "%s",
                    "account_level": 123
                  }
                }
                """.formatted(PUUID));
        when(henrikDevClient.getAccountProfile("Jennly1510", "LAN"))
                .thenAnswer(invocation -> {
                    asyncCorrelationId.set(MDC.get("correlation_id"));
                    return accountResponse;
                });
        when(henrikDevClient.getMmr("latam", "pc", "Jennly1510", "LAN"))
                .thenReturn(jsonMapper.readTree("""
                        {
                          "status": 200,
                          "data": {
                            "current": {
                              "tier": { "id": 18, "name": "Diamond 1" },
                              "rr": 38
                            }
                          }
                        }
                        """));
        when(henrikDevClient.getMatches(
                        "latam", "pc", "Jennly1510", "LAN", "competitive", 20))
                .thenReturn(List.of(
                        new HenrikDevMatchStats("Reyna", 20, 10, 10, 20, 10),
                        new HenrikDevMatchStats("Reyna", 15, 20, 5, 10, 5)));

        JsonNode stats;
        MDC.put("correlation_id", "correlation-123");
        try {
            stats = henrikDevService.getPlayerStats(
                    "latam", "pc", "Jennly1510", "LAN");
        } finally {
            MDC.clear();
        }

        assertEquals(123, stats.path("accountLevel").asInt());
        assertEquals("Diamond 1", stats.path("rank").asText());
        assertEquals(38, stats.path("rr").asInt());
        assertEquals(1.17, stats.path("kd").asDouble());
        assertEquals(25.0, stats.path("headshotPercentage").asDouble());
        assertEquals("Reyna", stats.path("mainAgent").asText());
        assertEquals("correlation-123", asyncCorrelationId.get());
        verify(henrikDevClient).getMatches(
                "latam", "pc", "Jennly1510", "LAN", "competitive", 20);
    }
}
