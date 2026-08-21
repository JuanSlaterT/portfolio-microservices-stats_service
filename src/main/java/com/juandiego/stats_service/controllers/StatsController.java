package com.juandiego.stats_service.controllers;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.juandiego.stats_service.services.HenrikDevService;
import com.juandiego.stats_service.services.OPGGService;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import org.springframework.web.bind.annotation.GetMapping;


@RestController
@RequestMapping("/api/stats")
public class StatsController {
    private final HenrikDevService henrikDevService;
    private final OPGGService opggService;
    private final JsonMapper jsonMapper;
    public StatsController(JsonMapper jsonMapper, OPGGService opggService, HenrikDevService henrikDevService){
        this.opggService = opggService;
        this.jsonMapper = jsonMapper;
        this.henrikDevService = henrikDevService;
    }

    @GetMapping({"", "/"})
    public JsonNode getStats() {
        ObjectNode stats = jsonMapper.createObjectNode();
        JsonNode lolStats =  this.opggService.getSummonerStats("LAN", "Jennly1510", "LAN");
        stats.putIfAbsent("lol", lolStats);
        stats.putIfAbsent("valorant", this.henrikDevService.getPlayerStats("na", "PC", "Jennly1510", "LAN"));
        return stats;

    }
    
}
