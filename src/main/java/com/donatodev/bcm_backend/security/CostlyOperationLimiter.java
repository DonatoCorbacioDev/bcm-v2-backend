/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import com.donatodev.bcm_backend.exception.TooManyRequestsException;
import com.donatodev.bcm_backend.jwt.RateLimitBucketSource;
import com.donatodev.bcm_backend.util.AuthenticatedUserUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Per-user budget for {@link CostlyOperation} endpoints (OWASP API4). Keyed by
 * the authenticated username, not the IP: a logged-in user switching networks
 * keeps the same budget, and colleagues behind one office IP don't share it.
 * Same Redis-backed buckets as the login limiter.
 */
@Component
public class CostlyOperationLimiter implements HandlerInterceptor {

    static final String MESSAGE = "Troppe richieste per questa operazione: riprova tra un minuto";

    private final RateLimitBucketSource buckets;
    private final int llmPerMinute;
    private final int heavyPerMinute;
    private final SecurityEvents securityEvents;

    public CostlyOperationLimiter(RateLimitBucketSource buckets, SecurityEvents securityEvents,
            @Value("${rate-limit.llm-per-minute:5}") int llmPerMinute,
            @Value("${rate-limit.heavy-per-minute:20}") int heavyPerMinute) {
        this.buckets = buckets;
        this.securityEvents = securityEvents;
        this.llmPerMinute = llmPerMinute;
        this.heavyPerMinute = heavyPerMinute;
    }

    // Always true by contract: a request over the limit is stopped by the exception,
    // which GlobalExceptionHandler turns into a 429 with its message.
    @SuppressWarnings("java:S3516")
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        CostlyOperation costly = method.getMethodAnnotation(CostlyOperation.class);
        if (costly != null) {
            charge(costly.value(), SecurityEvents.operation(method));
        }
        return true;
    }

    /**
     * Takes one call of {@code cost} from the signed-in user's budget, or
     * refuses with a 429. For work a cheap endpoint only sometimes does, such
     * as reading a document's text that was never extracted: the endpoint
     * charges only when the work really runs. {@code operation} names it in
     * the security log. Without a login there is no one to charge.
     */
    public void charge(CostlyOperation.Cost cost, String operation) {
        String username = AuthenticatedUserUtils.getUsernameOrNull();
        // Every costly endpoint requires a login: without one, Spring Security answers first.
        if (username == null) {
            return;
        }
        boolean llm = cost == CostlyOperation.Cost.LLM;
        String key = "rate-limit:cost:" + (llm ? "llm:" : "heavy:") + username;
        if (!buckets.tryConsume(key, llm ? llmPerMinute : heavyPerMinute)) {
            securityEvents.recordEvent(SecurityEvents.Type.COST_LIMITED, operation);
            throw new TooManyRequestsException(MESSAGE);
        }
    }
}
