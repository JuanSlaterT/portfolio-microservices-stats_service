package com.juandiego.stats_service.clients;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;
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

import com.juandiego.stats_service.exceptions.OPGGServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;
import com.juandiego.stats_service.exceptions.ProviderServiceException;
import com.juandiego.stats_service.resilience.ProviderResiliencePolicy;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

import tools.jackson.databind.JsonNode;

@Component
public class OPGGClient {

    private static final Logger LOGGER = LoggerFactory.getLogger(OPGGClient.class);

    private static final String JSON_RPC_VERSION = "2.0";
    private static final int REQUEST_ID = 2;
    private static final String TOOLS_CALL_METHOD = "tools/call";
    private static final String SUMMONER_PROFILE_TOOL = "lol_get_summoner_profile";
    private static final String OPERATION_SUMMONER_PROFILE = "getSummonerProfile";

    private final RestClient restClient;
    private final ProviderResiliencePolicy resiliencePolicy;

    public OPGGClient(
            @Qualifier("opggRestClient") RestClient restClient,
            @Qualifier("opggResiliencePolicy") ProviderResiliencePolicy resiliencePolicy) {
        this.restClient = restClient;
        this.resiliencePolicy = resiliencePolicy;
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

        return execute(OPERATION_SUMMONER_PROFILE, () -> requireResponseBody(
                restClient.post()
                        .uri("")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .body(requestBody)
                        .retrieve()
                        .body(JsonNode.class)));
    }

    private JsonNode requireResponseBody(JsonNode responseBody) {
        if (responseBody == null) {
            throw new IllegalStateException("OP.GG returned an empty response body");
        }
        return responseBody;
    }

    private JsonNode execute(String operation, Supplier<JsonNode> request) {
        long startedAt = System.nanoTime();
        try {
            return resiliencePolicy.execute(() -> executeAttempt(operation, request));
        } catch (CallNotPermittedException exception) {
            OPGGServiceUnavailableException providerException = providerException(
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

    private JsonNode executeAttempt(String operation, Supplier<JsonNode> request) {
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

    private OPGGServiceUnavailableException providerException(
            String operation,
            ProviderFailureType failureType,
            Integer upstreamStatus,
            RuntimeException cause) {
        String message = switch (failureType) {
            case UNAVAILABLE -> "OP.GG is currently unavailable";
            case TIMEOUT -> "OP.GG request timed out";
            case CIRCUIT_OPEN -> "OP.GG circuit breaker is open";
            case UPSTREAM_ERROR -> "OP.GG returned an error response";
            case INVALID_RESPONSE -> "OP.GG returned an invalid response";
        };
        return new OPGGServiceUnavailableException(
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
}
