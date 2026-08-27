package com.juandiego.stats_service.clients;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.juandiego.stats_service.exceptions.HenrikDevServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;
import com.juandiego.stats_service.exceptions.ProviderServiceException;
import com.juandiego.stats_service.resilience.ProviderResiliencePolicy;
import com.juandiego.stats_service.responses.HenrikDevMatchStats;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class HenrikDevClient {

    private static final Logger LOGGER = LoggerFactory.getLogger(HenrikDevClient.class);
    private static final String OPERATION_ACCOUNT_PROFILE = "getAccountProfile";
    private static final String OPERATION_MMR = "getMmr";
    private static final String OPERATION_MATCHES = "getMatches";

    private final RestClient restClient;
    private final JsonMapper jsonMapper;
    private final ProviderResiliencePolicy resiliencePolicy;

    public HenrikDevClient(
            @Qualifier("henrikDevRestClient") RestClient restClient,
            JsonMapper jsonMapper,
            @Qualifier("henrikDevResiliencePolicy") ProviderResiliencePolicy resiliencePolicy) {
        this.restClient = restClient;
        this.jsonMapper = jsonMapper;
        this.resiliencePolicy = resiliencePolicy;
    }

    public JsonNode getAccountProfile(String gameName, String tagLine) {
        return execute(OPERATION_ACCOUNT_PROFILE, () -> requireResponseBody(
                restClient.get()
                        .uri(uriBuilder -> uriBuilder
                                .pathSegment("valorant", "v2", "account", gameName, tagLine)
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(JsonNode.class)));
    }

    public JsonNode getMmr(String region, String platform, String gameName, String tagLine) {
        return execute(OPERATION_MMR, () -> requireResponseBody(
                restClient.get()
                        .uri(uriBuilder -> uriBuilder
                                .pathSegment("valorant", "v3", "mmr", region, platform, gameName, tagLine)
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(JsonNode.class)));
    }

    public List<HenrikDevMatchStats> getMatches(
            String region,
            String platform,
            String gameName,
            String tagLine,
            String mode,
            int size) {
        return execute(OPERATION_MATCHES, () -> restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment("valorant", "v4", "matches", region, platform, gameName, tagLine)
                        .queryParam("mode", mode)
                        .queryParam("size", size)
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    if (response.getStatusCode().isError()) {
                        throw new HenrikDevServiceUnavailableException(
                                OPERATION_MATCHES,
                                ProviderFailureType.UPSTREAM_ERROR,
                                response.getStatusCode().value(),
                                "HenrikDev returned an error response",
                                null);
                    }
                    return readPlayerMatchesResponse(response.getBody(), gameName, tagLine);
                }));
    }

    private List<HenrikDevMatchStats> readPlayerMatchesResponse(
            InputStream responseBody,
            String gameName,
            String tagLine) {
        try {
            return readPlayerMatches(responseBody, gameName, tagLine);
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("HenrikDev returned a malformed matches response", exception);
        }
    }

    private List<HenrikDevMatchStats> readPlayerMatches(
            InputStream responseBody,
            String gameName,
            String tagLine)
            throws IOException {
        if (responseBody == null) {
            throw unexpectedMatchesResponse("response body is missing");
        }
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

    private JsonNode requireResponseBody(JsonNode responseBody) {
        if (responseBody == null) {
            throw new IllegalStateException("HenrikDev returned an empty response body");
        }
        return responseBody;
    }

    private <T> T execute(String operation, Supplier<T> request) {
        long startedAt = System.nanoTime();
        try {
            return resiliencePolicy.execute(() -> executeAttempt(operation, request));
        } catch (CallNotPermittedException exception) {
            HenrikDevServiceUnavailableException providerException = providerException(
                    operation,
                    ProviderFailureType.CIRCUIT_OPEN,
                    null,
                    exception);
            logFailure(providerException, startedAt);
            throw providerException;
        } catch (ProviderServiceException exception) {
            logFailure(exception, startedAt);
            throw exception;
        }
    }

    private <T> T executeAttempt(String operation, Supplier<T> request) {
        try {
            return request.get();
        } catch (ProviderServiceException exception) {
            throw exception;
        } catch (ResourceAccessException exception) {
            ProviderFailureType failureType = isTimeout(exception)
                    ? ProviderFailureType.TIMEOUT
                    : ProviderFailureType.UNAVAILABLE;
            throw providerException(
                    operation,
                    failureType,
                    null,
                    exception);
        } catch (RestClientResponseException exception) {
            throw providerException(
                    operation,
                    ProviderFailureType.UPSTREAM_ERROR,
                    exception.getStatusCode().value(),
                    exception);
        } catch (RestClientException | IllegalStateException exception) {
            throw providerException(
                    operation,
                    ProviderFailureType.INVALID_RESPONSE,
                    null,
                    exception);
        }
    }

    private HenrikDevServiceUnavailableException providerException(
            String operation,
            ProviderFailureType failureType,
            Integer upstreamStatus,
            RuntimeException cause) {
        String message = switch (failureType) {
            case UNAVAILABLE -> "HenrikDev is currently unavailable";
            case TIMEOUT -> "HenrikDev request timed out";
            case CIRCUIT_OPEN -> "HenrikDev circuit breaker is open";
            case UPSTREAM_ERROR -> "HenrikDev returned an error response";
            case INVALID_RESPONSE -> "HenrikDev returned an invalid response";
        };
        return new HenrikDevServiceUnavailableException(
                operation,
                failureType,
                upstreamStatus,
                message,
                cause);
    }

    private boolean isTimeout(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException
                    || current instanceof TimeoutException) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return false;
    }

    private void logFailure(ProviderServiceException exception, long startedAt) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        LOGGER.atError()
                .addKeyValue("event", "provider.request_failed")
                .addKeyValue("provider", exception.getProvider())
                .addKeyValue("operation", exception.getOperation())
                .addKeyValue("error_code", exception.getFailureType().getCode())
                .addKeyValue("upstream_status", exception.getUpstreamStatus())
                .addKeyValue("duration_ms", durationMs)
                .addKeyValue("exception_type", rootCauseType(exception))
                .addKeyValue("circuit_state", resiliencePolicy.getCircuitState())
                .log("External provider request failed");
    }

    private String rootCauseType(Throwable exception) {
        Throwable current = exception;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getClass().getName();
    }

    private record ParsedStats(
            long kills,
            long deaths,
            long headshots,
            long bodyshots,
            long legshots) {
    }
}
