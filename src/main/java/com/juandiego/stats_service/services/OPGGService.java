package com.juandiego.stats_service.services;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.juandiego.stats_service.clients.OPGGClient;
import com.juandiego.stats_service.exceptions.OPGGServiceUnavailableException;
import com.juandiego.stats_service.exceptions.ProviderFailureType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class OPGGService {
    private static final String OPERATION_SUMMONER_PROFILE = "getSummonerProfile";

    private final JsonMapper jsonMapper;
    private final OPGGClient opggClient;

    public OPGGService(JsonMapper jsonMapper, OPGGClient opggClient) {
        this.jsonMapper = jsonMapper;
        this.opggClient = opggClient;
    }

    public JsonNode getSummonerStats(String region, String gameName, String tagLine) {
        JsonNode response = opggClient.getSummonerProfile(region, gameName, tagLine);
        
        String profile = response.path("result")
                .path("content")
                .path(0)
                .path("text")
                .asText();

        if (profile.isBlank()) {
            throw unexpectedResponse("summoner profile is empty");
        }
        Matcher levelMatcher = Pattern.compile(
            "Summoner\\((?:[^,]*,){9,10}(\\d+),")
            .matcher(profile);
        Matcher soloRankMatcher = Pattern.compile(
                "LeagueStat\\(\"SOLORANKED\",TierInfo\\(\"([^\"]+)\",(\\d+),(\\d+),[^)]*\\),(\\d+),(\\d+),")
                .matcher(profile);
        Matcher championMatcher = Pattern.compile(
                "MostChampions\\(\"RANKED\",[^\\[]*\\[ChampionStat\\([^)]*,\"([^\"]+)\"\\)")
                .matcher(profile);
        if (!levelMatcher.find() || !soloRankMatcher.find() || !championMatcher.find()) {
            throw unexpectedResponse("summoner profile format is unexpected");
        }

        int level = Integer.parseInt(levelMatcher.group(1));
        String tier = soloRankMatcher.group(1);
        int division = Integer.parseInt(soloRankMatcher.group(2));
        int lp = Integer.parseInt(soloRankMatcher.group(3));
        int wins = Integer.parseInt(soloRankMatcher.group(4));
        int losses = Integer.parseInt(soloRankMatcher.group(5));
        int totalGames = wins + losses;
        double winRate = totalGames == 0
                ? 0.0
                : Math.round((wins * 10000.0) / totalGames) / 100.0;

        String romanDivision = switch (division) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            default -> throw unexpectedResponse("rank division is invalid");
        };

        ObjectNode stats = jsonMapper.createObjectNode();
        stats.put("level", level);
        stats.put("rank", tier + " " + romanDivision);
        stats.put("lp", lp);
        stats.put("wins", wins);
        stats.put("losses", losses);
        stats.put("winRate", winRate);
        stats.put("mostPlayedChampion", championMatcher.group(1));
        return stats;
    }

    private OPGGServiceUnavailableException unexpectedResponse(String detail) {
        return new OPGGServiceUnavailableException(
                OPERATION_SUMMONER_PROFILE,
                ProviderFailureType.INVALID_RESPONSE,
                null,
                "OP.GG returned an invalid response",
                new IllegalStateException(detail));
    }
}
