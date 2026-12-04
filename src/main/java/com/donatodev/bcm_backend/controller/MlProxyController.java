/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.controller;

import com.donatodev.bcm_backend.security.CostlyOperation;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.donatodev.bcm_backend.dto.AskAgentRequest;
import com.donatodev.bcm_backend.security.ExperimentalAi;
import com.donatodev.bcm_backend.service.MlProxyService;

import jakarta.validation.Valid;

/**
 * Exposes the ML forecast/risk-score data to the authenticated frontend.
 * The frontend must call these endpoints instead of the FastAPI service
 * directly, so every request is authenticated and tenant-scoped.
 */
@RestController
@ExperimentalAi
public class MlProxyController {

    private final MlProxyService mlProxyService;

    public MlProxyController(MlProxyService mlProxyService) {
        this.mlProxyService = mlProxyService;
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @GetMapping("/forecast")
    public ResponseEntity<String> getForecast(@RequestParam(defaultValue = "3") int months) {
        return mlProxyService.getForecast(months);
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @GetMapping("/agent/insights")
    @CostlyOperation(CostlyOperation.Cost.LLM)
    public ResponseEntity<String> getAgentInsights(@RequestParam(defaultValue = "3") int months) {
        return mlProxyService.getAgentInsights(months);
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @PostMapping("/agent/ask")
    @CostlyOperation(CostlyOperation.Cost.LLM)
    public ResponseEntity<String> askAgent(@Valid @RequestBody AskAgentRequest request) {
        return mlProxyService.askAgent(request.question());
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @GetMapping("/risk-scores")
    public ResponseEntity<String> getRiskScores() {
        return mlProxyService.getRiskScores();
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @GetMapping("/anomalies")
    public ResponseEntity<String> getAnomalies() {
        return mlProxyService.getAnomalies();
    }
}
