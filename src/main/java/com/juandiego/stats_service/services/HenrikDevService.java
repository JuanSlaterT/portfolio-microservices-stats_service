package com.juandiego.stats_service.services;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import jakarta.annotation.PreDestroy;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import com.juandiego.stats_service.clients.HenrikDevClient;
import com.juandiego.stats_service.exceptions.HenrikDevServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;
import com.juandiego.stats_service.responses.HenrikDevMatchStats;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class HenrikDevService {

    private static final String COMPETITIVE_MODE = "competitive";
    private static final int MATCH_HISTORY_SIZE = 20;
    private static final String OPERATION_PLAYER_STATS = "getPlayerStats";

    private final JsonMapper jsonMapper;
    private final HenrikDevClient henrikDevClient;
    private final ExecutorService requestExecutor;

    public HenrikDevService(JsonMapper jsonMapper, HenrikDevClient henrikDevClient) {
        this.jsonMapper = jsonMapper;
        this.henrikDevClient = henrikDevClient;
        this.requestExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    public JsonNode getPlayerStats(String region, String platform, String gameName, String tagLine) {
        CompletableFuture<JsonNode> accountFuture = supplyAsync(
                () -> henrikDevClient.getAccountProfile(gameName, tagLine));
        CompletableFuture<JsonNode> mmrFuture = supplyAsync(
                () -> henrikDevClient.getMmr(region, platform, gameName, tagLine));
        CompletableFuture<List<HenrikDevMatchStats>> matchesFuture = supplyAsync(
                () -> henrikDevClient.getMatches(
                        region,
                        platform,
                        gameName,
                        tagLine,
                        COMPETITIVE_MODE,
                        MATCH_HISTORY_SIZE));

        awaitRequests(accountFuture, mmrFuture, matchesFuture);

        JsonNode accountData = requireObject(
                accountFuture.join().path("data"),
                "account data");
        int accountLevel = requireInt(accountData, "account_level", "account data");

        JsonNode currentMmr = requireObject(
                mmrFuture.join().path("data").path("current"),
                "current MMR data");
        String rank = requireText(
                requireObject(currentMmr.path("tier"), "current MMR tier"),
                "name",
                "current MMR tier");
        int rr = requireInt(currentMmr, "rr", "current MMR data");

        List<HenrikDevMatchStats> matches = matchesFuture.join();
        MatchTotals totals = aggregateMatches(matches);

        double kd = totals.deaths() == 0
                ? totals.kills()
                : round(totals.kills() / (double) totals.deaths(), 2);
        long totalShots = totals.headshots() + totals.bodyshots() + totals.legshots();
        double headshotPercentage = totalShots == 0
                ? 0.0
                : round(totals.headshots() * 100.0 / totalShots, 1);

        ObjectNode stats = jsonMapper.createObjectNode();
        stats.put("accountLevel", accountLevel);
        stats.put("rank", rank);
        stats.put("rr", rr);
        stats.put("kd", kd);
        stats.put("headshotPercentage", headshotPercentage);
        stats.put("mainAgent", totals.mainAgent());
        return stats;
    }

    @PreDestroy
    void closeRequestExecutor() {
        requestExecutor.close();
    }

    private <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        Map<String, String> requestContext = MDC.getCopyOfContextMap();
        return CompletableFuture.supplyAsync(
                () -> executeWithMdc(requestContext, supplier),
                requestExecutor);
    }

    private <T> T executeWithMdc(Map<String, String> requestContext, Supplier<T> supplier) {
        Map<String, String> previousContext = MDC.getCopyOfContextMap();
        try {
            if (requestContext == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(requestContext);
            }
            return supplier.get();
        } finally {
            if (previousContext == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previousContext);
            }
        }
    }

    private void awaitRequests(CompletableFuture<?>... requests) {
        try {
            CompletableFuture.allOf(requests).join();
        } catch (CompletionException exception) {
            for (CompletableFuture<?> request : requests) {
                request.cancel(true);
            }

            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("Could not retrieve HenrikDev player stats", cause);
        }
    }

    private MatchTotals aggregateMatches(List<HenrikDevMatchStats> matches) {
        long kills = 0;
        long deaths = 0;
        long headshots = 0;
        long bodyshots = 0;
        long legshots = 0;
        Map<String, Integer> agentGames = new LinkedHashMap<>();

        for (HenrikDevMatchStats match : matches) {
            kills += match.kills();
            deaths += match.deaths();
            headshots += match.headshots();
            bodyshots += match.bodyshots();
            legshots += match.legshots();
            agentGames.merge(match.agent(), 1, Integer::sum);
        }

        String mainAgent = null;
        int mostGames = 0;
        for (Map.Entry<String, Integer> entry : agentGames.entrySet()) {
            if (entry.getValue() > mostGames) {
                mainAgent = entry.getKey();
                mostGames = entry.getValue();
            }
        }

        return new MatchTotals(kills, deaths, headshots, bodyshots, legshots, mainAgent);
    }

    private JsonNode requireObject(JsonNode node, String context) {
        if (!node.isObject()) {
            throw unexpectedResponse("missing or invalid " + context);
        }
        return node;
    }

    private String requireText(JsonNode node, String field, String context) {
        JsonNode value = node.path(field);
        if (!value.isString()) {
            throw unexpectedResponse("missing or invalid " + context + "." + field);
        }
        return value.asString();
    }

    private int requireInt(JsonNode node, String field, String context) {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw unexpectedResponse("missing or invalid " + context + "." + field);
        }
        return value.asInt();
    }

    private HenrikDevServiceUnavailableException unexpectedResponse(String detail) {
        return new HenrikDevServiceUnavailableException(
                OPERATION_PLAYER_STATS,
                ProviderFailureType.INVALID_RESPONSE,
                null,
                "HenrikDev returned an invalid response",
                new IllegalStateException(detail));
    }

    private double round(double value, int decimals) {
        double factor = Math.pow(10, decimals);
        return Math.round(value * factor) / factor;
    }

    private record MatchTotals(
            long kills,
            long deaths,
            long headshots,
            long bodyshots,
            long legshots,
            String mainAgent) {
    }
}
