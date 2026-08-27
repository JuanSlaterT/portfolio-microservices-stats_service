package com.juandiego.stats_service.clients;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.juandiego.stats_service.exceptions.HenrikDevServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;
import com.juandiego.stats_service.resilience.ProviderResiliencePolicy;
import com.juandiego.stats_service.resilience.ProviderResilienceProperties;
import com.juandiego.stats_service.responses.HenrikDevMatchStats;

import tools.jackson.databind.json.JsonMapper;

class HenrikDevClientTests {

    private static final String PUUID = "efcb381a-3b07-5ae0-b69c-6d4007f45b80";

    @Test
    void streamsOnlyTheRequestedPlayersMatchStats() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HenrikDevClient client = createClient(builder);

        server.expect(once(), requestTo(
                        "https://api.henrikdev.xyz/valorant/v4/matches/latam/pc/"
                                + "Jennly1510/LAN?mode=competitive&size=20"))
                .andExpect(header("Authorization", "test-api-key"))
                .andRespond(withSuccess("""
                        {
                          "status": 200,
                          "data": [
                            {
                              "metadata": { "unused": { "large": [1, 2, 3] } },
                              "players": [
                                {
                                  "puuid": "another-player",
                                  "name": "AnotherPlayer",
                                  "tag": "NA1",
                                  "agent": { "name": "Sova" },
                                  "stats": {
                                    "kills": 999,
                                    "deaths": 1,
                                    "headshots": 999,
                                    "bodyshots": 0,
                                    "legshots": 0
                                  },
                                  "unused": { "large": [1, 2, 3] }
                                },
                                {
                                  "puuid": "%s",
                                  "name": "Jennly1510",
                                  "tag": "LAN",
                                  "agent": { "id": "agent-id", "name": "Reyna" },
                                  "stats": {
                                    "score": 5000,
                                    "kills": 20,
                                    "deaths": 10,
                                    "assists": 5,
                                    "headshots": 10,
                                    "bodyshots": 20,
                                    "legshots": 10,
                                    "damage": { "dealt": 3000, "received": 2500 }
                                  }
                                }
                              ],
                              "rounds": [{ "unused": { "large": [1, 2, 3] } }],
                              "kills": [{ "unused": { "large": [1, 2, 3] } }]
                            }
                          ]
                        }
                        """.formatted(PUUID), MediaType.APPLICATION_JSON));

        List<HenrikDevMatchStats> matches = client.getMatches(
                "latam",
                "pc",
                "Jennly1510",
                "LAN",
                "competitive",
                20);

        assertEquals(List.of(new HenrikDevMatchStats("Reyna", 20, 10, 10, 20, 10)), matches);
        server.verify();
    }

    @Test
    void mapsUpstreamHttpErrorsToTheProviderContract() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HenrikDevClient client = createClient(builder);

        server.expect(once(), requestTo(
                        "https://api.henrikdev.xyz/valorant/v2/account/Jennly1510/LAN"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        HenrikDevServiceUnavailableException exception = assertThrows(
                HenrikDevServiceUnavailableException.class,
                () -> client.getAccountProfile("Jennly1510", "LAN"));

        assertEquals("henrikdev", exception.getProvider());
        assertEquals("getAccountProfile", exception.getOperation());
        assertEquals(ProviderFailureType.UPSTREAM_ERROR, exception.getFailureType());
        assertEquals(429, exception.getUpstreamStatus());
        server.verify();
    }

    @Test
    void mapsMalformedMatchPayloadsToTheProviderContract() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HenrikDevClient client = createClient(builder);

        server.expect(once(), requestTo(
                        "https://api.henrikdev.xyz/valorant/v4/matches/latam/pc/"
                                + "Jennly1510/LAN?mode=competitive&size=20"))
                .andRespond(withSuccess("{not-json", MediaType.APPLICATION_JSON));

        HenrikDevServiceUnavailableException exception = assertThrows(
                HenrikDevServiceUnavailableException.class,
                () -> client.getMatches(
                        "latam",
                        "pc",
                        "Jennly1510",
                        "LAN",
                        "competitive",
                        20));

        assertEquals("henrikdev", exception.getProvider());
        assertEquals("getMatches", exception.getOperation());
        assertEquals(ProviderFailureType.INVALID_RESPONSE, exception.getFailureType());
        assertNull(exception.getUpstreamStatus());
        server.verify();
    }

    private HenrikDevClient createClient(RestClient.Builder builder) {
        ProviderResilienceProperties properties = new ProviderResilienceProperties();
        ProviderResiliencePolicy policy = new ProviderResiliencePolicy("henrikdev", properties);
        return new HenrikDevClient(
                builder
                        .baseUrl("https://api.henrikdev.xyz")
                        .defaultHeader("Authorization", "test-api-key")
                        .build(),
                JsonMapper.builder().build(),
                policy);
    }
}
