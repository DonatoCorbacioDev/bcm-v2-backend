/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.lang.reflect.Method;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import com.donatodev.bcm_backend.controller.MlProxyController;
import com.donatodev.bcm_backend.jwt.RateLimitBucketSource;

/** The paths the HTTP test cannot take: Spring Security answers before a costly endpoint without a login. */
class CostlyOperationLimiterUnitTest {

    private final RateLimitBucketSource buckets = mock(RateLimitBucketSource.class);
    private final CostlyOperationLimiter limiter = new CostlyOperationLimiter(buckets, mock(SecurityEvents.class), 5, 20);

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
}
