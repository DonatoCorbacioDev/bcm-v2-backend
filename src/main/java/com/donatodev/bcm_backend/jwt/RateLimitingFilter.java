/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.jwt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.donatodev.bcm_backend.security.SecurityEvents;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(1)
public class RateLimitingFilter extends OncePerRequestFilter {

    /**
     * Each call sends an email to an address the caller picks, or reads the whole
     * organization: kept low, so BCM cannot be used to spam any address and get its
     * domain blocklisted (OWASP API4/API6).
     */
    private static final Set<String> COSTLY_PATHS = Set.of(
            "/auth/forgot-password",
            "/organizations/register", "/organizations/register/resend",
            "/users/invite",
            "/organizations/me/deletion",
            "/organizations/me/export");

    /**
     * Each call checks a secret. Guessing is stopped where the secret lives: an
     * account locks after 5 wrong passwords or 2FA codes (LoginLockout), an emailed
     * code dies after 5 wrong tries, a link token is 256 bits. The per-IP limit is
     * only a brake, high enough for a whole office behind one router.
     */
    private static final Set<String> ATTEMPT_PATHS = Set.of(
            "/auth/login", "/auth/2fa/verify", "/auth/2fa/enroll/setup", "/auth/2fa/enroll/confirm",
            "/auth/reset-password", "/auth/complete-invite", "/auth/reauth",
            "/organizations/register/confirm", "/organizations/me/deletion/confirm");

    private static final String REFRESH_PATH = "/auth/refresh";

    private static final String BUCKET_KEY_PREFIX = "rate-limit:";

    private final RateLimitBucketSource bucketSource;
    private final SecurityEvents securityEvents;

    @Value("${rate-limit.requests-per-minute:5}")
    private int requestsPerMinute;

    @Value("${rate-limit.attempts-per-minute:30}")
    private int attemptsPerMinute;

    @Value("${rate-limit.refresh-requests-per-minute:30}")
    private int refreshRequestsPerMinute;

    public RateLimitingFilter(RateLimitBucketSource bucketSource, SecurityEvents securityEvents) {
        this.bucketSource = bucketSource;
        this.securityEvents = securityEvents;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String path = request.getServletPath();
        OptionalInt limit = limitFor(path);
        // One counter per action and address: three colleagues signing in from the
        // same office, or an admin sending invites, never use up each other's.
        if (limit.isPresent()
                && !bucketSource.tryConsume(BUCKET_KEY_PREFIX + path + ":" + request.getRemoteAddr(), limit.getAsInt())) {
            securityEvents.recordEvent(SecurityEvents.Type.RATE_LIMITED, path);
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            // Written by hand: UTF-8 declared, not the servlet's ISO-8859-1 (ASVS 4.1.1).
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(
                    "{\"status\":429,\"message\":\"Too many requests. Please try again later.\"}");
            return;
        }

        filterChain.doFilter(request, response);
    }

    /** Requests a minute per address for this path; empty when it is not limited here. */
    private OptionalInt limitFor(String path) {
        if (COSTLY_PATHS.contains(path)) {
            return OptionalInt.of(requestsPerMinute);
        }
        if (ATTEMPT_PATHS.contains(path)) {
            return OptionalInt.of(attemptsPerMinute);
        }
        return REFRESH_PATH.equals(path) ? OptionalInt.of(refreshRequestsPerMinute) : OptionalInt.empty();
    }
}
