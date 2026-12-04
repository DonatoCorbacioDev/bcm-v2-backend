/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import com.donatodev.bcm_backend.exception.FeatureNotAvailableException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Switches off the {@link ExperimentalAi} endpoints while the interface hides
 * them: the hidden AI features must not answer to whoever knows their address
 * (AI Act review 2026-12-04, EUAI-003). Off unless
 * {@code bcm.ai.experimental.enabled=true}.
 */
@Component
public class ExperimentalAiGate implements HandlerInterceptor {

    private final boolean enabled;

    public ExperimentalAiGate(@Value("${bcm.ai.experimental.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    // Always true by contract: a switched-off endpoint is stopped by the exception,
    // which GlobalExceptionHandler turns into a 404.
    @SuppressWarnings("java:S3516")
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (enabled || !(handler instanceof HandlerMethod method)) {
            return true;
        }
        if (method.hasMethodAnnotation(ExperimentalAi.class)
                || method.getBeanType().isAnnotationPresent(ExperimentalAi.class)) {
            throw new FeatureNotAvailableException();
        }
        return true;
    }
}
