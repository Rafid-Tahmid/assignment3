// Serves the running token totals and processed audio seconds.


package com.rafid.speechtotext.controller;

import com.rafid.speechtotext.model.GlobalStatsResponse;
import com.rafid.speechtotext.model.GlobalUsageResponse;
import com.rafid.speechtotext.service.GlobalStatsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/global")
public class GlobalStatsController {

    private final GlobalStatsService globalStatsService;

    public GlobalStatsController(GlobalStatsService globalStatsService) {
        this.globalStatsService = globalStatsService;
    }

    @GetMapping("/stats")
    public GlobalStatsResponse getGlobalStats() {
        return globalStatsService.getStats();
    }

    @GetMapping("/usage")
    public GlobalUsageResponse getGlobalUsage() {
        return new GlobalUsageResponse(
                globalStatsService.getUsageSeconds());
    }
}