/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import java.lang.reflect.Method;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import com.donatodev.bcm_backend.controller.MlProxyController;
import com.donatodev.bcm_backend.exception.TooManyRequestsException;
import com.donatodev.bcm_backend.jwt.RateLimitBucketSource;

/** The paths the HTTP test cannot take: Spring Security answers before a costly endpoint without a login. */
class CostlyOperationLimiterUnitTest {

    private final RateLimitBucketSource buckets = mock(RateLimitBucketSource.class);
    private final SecurityEvents securityEvents = mock(SecurityEvents.class);
    private final CostlyOperationLimiter limiter = new CostlyOperationLimiter(buckets, securityEvents, 5, 20);

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("a costly endpoint reached without a login is let through to Spring Security, which refuses it")
    void costlyWithoutALogin() throws Exception {
        Method askAgent = java.util.Arrays.stream(MlProxyController.class.getMethods())
                .filter(m -> m.getName().equals("askAgent")).findFirst().orElseThrow();
        HandlerMethod handler = new HandlerMethod(mock(MlProxyController.class), askAgent);

        assertThat(limiter.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), handler)).isTrue();
        verifyNoInteractions(buckets);
    }

    @Test
    @DisplayName("charge without a login takes nothing: there is no one to charge")
    void chargeWithoutALogin() {
        limiter.charge(CostlyOperation.Cost.HEAVY, "op");

        verifyNoInteractions(buckets);
    }

    @Test
    @DisplayName("charge takes from the user's HEAVY bucket and refuses with a 429 when it is empty")
    void chargeOverTheBudget() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("alice", null, List.of()));
        when(buckets.tryConsume(eq("rate-limit:cost:heavy:alice"), anyInt())).thenReturn(true, false);

        limiter.charge(CostlyOperation.Cost.HEAVY, "op");
        assertThatThrownBy(() -> limiter.charge(CostlyOperation.Cost.HEAVY, "op"))
                .isInstanceOf(TooManyRequestsException.class);
        verify(buckets, times(2)).tryConsume("rate-limit:cost:heavy:alice", 20);
        verify(securityEvents).recordEvent(SecurityEvents.Type.COST_LIMITED, "op");
    }
}
