/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.donatodev.bcm_backend.security.CostlyOperationLimiter;
import com.donatodev.bcm_backend.security.ExperimentalAiGate;
import com.donatodev.bcm_backend.security.PublicDemoGuard;
import com.donatodev.bcm_backend.security.WriteBudgetLimiter;

/** Registers the MVC interceptors. */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final PublicDemoGuard publicDemoGuard;
    private final CostlyOperationLimiter costlyOperationLimiter;
    private final WriteBudgetLimiter writeBudgetLimiter;
    private final ExperimentalAiGate experimentalAiGate;

    public WebMvcConfig(PublicDemoGuard publicDemoGuard, CostlyOperationLimiter costlyOperationLimiter,
            WriteBudgetLimiter writeBudgetLimiter, ExperimentalAiGate experimentalAiGate) {
        this.publicDemoGuard = publicDemoGuard;
        this.costlyOperationLimiter = costlyOperationLimiter;
        this.writeBudgetLimiter = writeBudgetLimiter;
        this.experimentalAiGate = experimentalAiGate;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // First: a switched-off endpoint answers 404 before spending any budget.
        registry.addInterceptor(experimentalAiGate);
        registry.addInterceptor(publicDemoGuard);
        registry.addInterceptor(costlyOperationLimiter);
        registry.addInterceptor(writeBudgetLimiter);
    }
}
