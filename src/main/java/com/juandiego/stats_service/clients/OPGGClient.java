package com.juandiego.stats_service.clients;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.juandiego.stats_service.exceptions.OPGGServiceUnavailableException;

import tools.jackson.databind.JsonNode;

@Component
public class OPGGClient {

    private static final String JSON_RPC_VERSION = "2.0";
    private static final int REQUEST_ID = 2;
    private static final String TOOLS_CALL_METHOD = "tools/call";
    private static final String SUMMONER_PROFILE_TOOL = "lol_get_summoner_profile";

    private final RestClient restClient;

    public OPGGClient(
            RestClient.Builder builder,
            @Value("${services.opgg.url}") String baseUrl) {
        this.restClient = builder
                .baseUrl(baseUrl)
                .build();
    }

    public JsonNode getSummonerProfile(String region, String gameName, String tagLine) {
        Map<String, Object> arguments = Map.of(
                "region", region,
                "game_name", gameName,
                "tag_line", tagLine,
                "desired_output_fields", List.of("data.summoner"));

        Map<String, Object> requestBody = Map.of(
                "jsonrpc", JSON_RPC_VERSION,
                "id", REQUEST_ID,
                "method", TOOLS_CALL_METHOD,
                "params", Map.of(
                        "name", SUMMONER_PROFILE_TOOL,
                        "arguments", arguments));

        return execute(() -> restClient.post()
                .uri("")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class));
    }

    private JsonNode execute(Supplier<JsonNode> request) {
        try {
            return request.get();
        } catch (ResourceAccessException exception) {
            throw new OPGGServiceUnavailableException(
                    "OP.GG service is currently unavailable",
                    exception);
        }
    }
}
