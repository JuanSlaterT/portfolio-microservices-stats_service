package com.juandiego.stats_service.responses;

public record HenrikDevMatchStats(
        String agent,
        long kills,
        long deaths,
        long headshots,
        long bodyshots,
        long legshots) {
}
