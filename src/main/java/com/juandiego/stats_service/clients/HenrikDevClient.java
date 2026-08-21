package com.juandiego.stats_service.clients;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.juandiego.stats_service.exceptions.HenrikDevServiceUnavailableException;
import com.juandiego.stats_service.responses.HenrikDevMatchStats;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class HenrikDevClient {

    private final RestClient restClient;
    private final JsonMapper jsonMapper;

    public HenrikDevClient(
            RestClient.Builder builder,
            JsonMapper jsonMapper,
            @Value("${services.henrikdev.url}") String baseUrl,
            @Value("${services.henrikdev.api-key}") String apiKey) {
        this.jsonMapper = jsonMapper;
        this.restClient = builder
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, apiKey)
                .build();
    }

    public JsonNode getAccountProfile(String gameName, String tagLine) {
        return execute(() -> restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment("valorant", "v2", "account", gameName, tagLine)
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class));
    }

    public JsonNode getMmr(String region, String platform, String gameName, String tagLine) {
        return execute(() -> restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment("valorant", "v3", "mmr", region, platform, gameName, tagLine)
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class));
    }

    public List<HenrikDevMatchStats> getMatches(
            String region,
            String platform,
            String gameName,
            String tagLine,
            String mode,
            int size) {
        return execute(() -> restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment("valorant", "v4", "matches", region, platform, gameName, tagLine)
                        .queryParam("mode", mode)
                        .queryParam("size", size)
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    if (response.getStatusCode().isError()) {
                        throw new RestClientException(
                                "HenrikDev returned HTTP " + response.getStatusCode().value());
                    }
                    return readPlayerMatches(response.getBody(), gameName, tagLine);
                }));
    }

    private List<HenrikDevMatchStats> readPlayerMatches(
            InputStream responseBody,
            String gameName,
            String tagLine)
            throws IOException {
        try (JsonParser parser = jsonMapper.createParser(responseBody)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw unexpectedMatchesResponse("response root is not an object");
            }

            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                if ("data".equals(field)) {
                    if (valueToken != JsonToken.START_ARRAY) {
                        throw unexpectedMatchesResponse("data is not an array");
                    }
                    return readMatches(parser, gameName, tagLine);
                }
                parser.skipChildren();
            }

            throw unexpectedMatchesResponse("data is missing");
        }
    }

    private List<HenrikDevMatchStats> readMatches(
            JsonParser parser,
            String gameName,
            String tagLine)
            throws IOException {
        List<HenrikDevMatchStats> matches = new ArrayList<>();
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
            if (token != JsonToken.START_OBJECT) {
                throw unexpectedMatchesResponse("a match is not an object");
            }

            HenrikDevMatchStats stats = readMatch(parser, gameName, tagLine);
            if (stats == null) {
                throw unexpectedMatchesResponse("player was not present in a returned match");
            }
            matches.add(stats);
        }
        return List.copyOf(matches);
    }

    private HenrikDevMatchStats readMatch(
            JsonParser parser,
            String gameName,
            String tagLine)
            throws IOException {
        HenrikDevMatchStats playerStats = null;
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            if ("players".equals(field)) {
                if (valueToken != JsonToken.START_ARRAY) {
                    throw unexpectedMatchesResponse("match players is not an array");
                }
                playerStats = readPlayers(parser, gameName, tagLine);
            } else {
                parser.skipChildren();
            }
        }
        return playerStats;
    }

    private HenrikDevMatchStats readPlayers(
            JsonParser parser,
            String gameName,
            String tagLine)
            throws IOException {
        HenrikDevMatchStats playerStats = null;
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
            if (token != JsonToken.START_OBJECT) {
                throw unexpectedMatchesResponse("a player is not an object");
            }

            if (playerStats == null) {
                playerStats = readPlayer(parser, gameName, tagLine);
            } else {
                parser.skipChildren();
            }
        }
        return playerStats;
    }

    private HenrikDevMatchStats readPlayer(
            JsonParser parser,
            String gameName,
            String tagLine)
            throws IOException {
        String playerName = null;
        String playerTag = null;
        String agent = null;
        ParsedStats stats = null;

        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            switch (field) {
                case "name" -> {
                    playerName = requireStringValue(parser, valueToken, "player name");
                    if (!gameName.equalsIgnoreCase(playerName)) {
                        skipRemainingObject(parser);
                        return null;
                    }
                }
                case "tag" -> {
                    playerTag = requireStringValue(parser, valueToken, "player tag");
                    if (!tagLine.equalsIgnoreCase(playerTag)) {
                        skipRemainingObject(parser);
                        return null;
                    }
                }
                case "agent" -> agent = readAgent(parser, valueToken);
                case "stats" -> stats = readStats(parser, valueToken);
                default -> parser.skipChildren();
            }
        }

        if (!gameName.equalsIgnoreCase(playerName)
                || !tagLine.equalsIgnoreCase(playerTag)
                || agent == null
                || stats == null) {
            throw unexpectedMatchesResponse("target player data is incomplete");
        }
        return new HenrikDevMatchStats(
                agent,
                stats.kills(),
                stats.deaths(),
                stats.headshots(),
                stats.bodyshots(),
                stats.legshots());
    }

    private String readAgent(JsonParser parser, JsonToken token) throws IOException {
        if (token != JsonToken.START_OBJECT) {
            throw unexpectedMatchesResponse("player agent is not an object");
        }

        String agent = null;
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            if ("name".equals(field)) {
                agent = requireStringValue(parser, valueToken, "agent name");
            } else {
                parser.skipChildren();
            }
        }
        return agent;
    }

    private ParsedStats readStats(JsonParser parser, JsonToken token) throws IOException {
        if (token != JsonToken.START_OBJECT) {
            throw unexpectedMatchesResponse("player stats is not an object");
        }

        long kills = -1;
        long deaths = -1;
        long headshots = -1;
        long bodyshots = -1;
        long legshots = -1;

        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            switch (field) {
                case "kills" -> kills = requireNonNegativeLong(parser, valueToken, field);
                case "deaths" -> deaths = requireNonNegativeLong(parser, valueToken, field);
                case "headshots" -> headshots = requireNonNegativeLong(parser, valueToken, field);
                case "bodyshots" -> bodyshots = requireNonNegativeLong(parser, valueToken, field);
                case "legshots" -> legshots = requireNonNegativeLong(parser, valueToken, field);
                default -> parser.skipChildren();
            }
        }

        if (kills < 0 || deaths < 0 || headshots < 0 || bodyshots < 0 || legshots < 0) {
            throw unexpectedMatchesResponse("target player stats are incomplete");
        }
        return new ParsedStats(kills, deaths, headshots, bodyshots, legshots);
    }

    private String requireStringValue(JsonParser parser, JsonToken token, String field)
            throws IOException {
        if (token != JsonToken.VALUE_STRING || parser.getValueAsString().isBlank()) {
            throw unexpectedMatchesResponse(field + " is missing or invalid");
        }
        return parser.getValueAsString();
    }

    private long requireNonNegativeLong(JsonParser parser, JsonToken token, String field)
            throws IOException {
        if (!token.isNumeric()) {
            throw unexpectedMatchesResponse(field + " is missing or invalid");
        }
        long value = parser.getLongValue();
        if (value < 0) {
            throw unexpectedMatchesResponse(field + " cannot be negative");
        }
        return value;
    }

    private void skipRemainingObject(JsonParser parser) throws IOException {
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
            if (token == JsonToken.PROPERTY_NAME) {
                parser.nextToken();
                parser.skipChildren();
            }
        }
    }

    private IllegalStateException unexpectedMatchesResponse(String detail) {
        return new IllegalStateException("HenrikDev returned an unexpected matches response: " + detail);
    }

    private <T> T execute(Supplier<T> request) {
        try {
            return request.get();
        } catch (ResourceAccessException exception) {
            throw new HenrikDevServiceUnavailableException(
                    "HenrikDev service is currently unavailable",
                    exception);
        }
    }

    private record ParsedStats(
            long kills,
            long deaths,
            long headshots,
            long bodyshots,
            long legshots) {
    }
}
