/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import com.donatodev.bcm_backend.util.AuthenticatedUserUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Guards the public demo accounts, whose passwords are printed on the site.
 * <p>
 * Whoever uses one shares it with every other visitor. The nightly reset
 * restores the data, but until then one visitor could change the password or
 * turn on two-factor login and lock everyone else out.
 * <ul>
 * <li>The demo's responsabile ({@code bcm.demo.locked-username}) works as one
 * would, except the {@link DisabledInPublicDemo} endpoints.</li>
 * <li>The demo's administrator ({@code bcm.demo.read-only-username}) only
 * looks: an administrator reaches users, invitations (emails to any address),
 * bank details and the organization's deletion, so every request that would
 * change something is refused, save the few marked
 * {@link AllowedInReadOnlyDemo} (keeping the session, searching).</li>
 * </ul>
 * Both are never locked out by wrong passwords, and empty names lock nothing:
 * the default everywhere except the production demo.
 */
@Component
public class PublicDemoGuard implements HandlerInterceptor {

    static final String MESSAGE = "nella demo pubblica questa azione è disattivata";
    static final String READ_ONLY_MESSAGE = "nella demo da amministratore puoi guardare tutto, ma non modificare nulla";
    /** The methods that only read: everything else changes something. */
    private static final Set<String> READING = Set.of("GET", "HEAD", "OPTIONS");

    private final String lockedUsername;
    private final String readOnlyUsername;
    private final SecurityEvents securityEvents;

    public PublicDemoGuard(@Value("${bcm.demo.locked-username:}") String lockedUsername,
            @Value("${bcm.demo.read-only-username:}") String readOnlyUsername,
            SecurityEvents securityEvents) {
        this.lockedUsername = trimmed(lockedUsername);
        this.readOnlyUsername = trimmed(readOnlyUsername);
        this.securityEvents = securityEvents;
    }

    /** Whether the given user is one of the public demo accounts. */
    public boolean isPublicDemo(String username) {
        return matches(lockedUsername, username) || isReadOnlyDemo(username);
    }

    /** Whether the given user is the public demo's administrator, who only looks. */
    public boolean isReadOnlyDemo(String username) {
        return matches(readOnlyUsername, username);
    }

    /** Always lets the request on: a refusal is thrown, so the error handler answers 403 with the message. */
    @Override
    public boolean preHandle( // NOSONAR java:S3516 a refusal is an exception, never false
HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        String username = AuthenticatedUserUtils.getUsernameOrNull();
        if (method.hasMethodAnnotation(DisabledInPublicDemo.class) && isPublicDemo(username)) {
            throw refused(method, MESSAGE);
        }
        if (isReadOnlyDemo(username) && !READING.contains(request.getMethod())
                && !method.hasMethodAnnotation(AllowedInReadOnlyDemo.class)) {
            throw refused(method, READ_ONLY_MESSAGE);
        }
        return true;
    }

    /** The refusal to throw, recorded once as a demo block. */
    private DemoBlockedException refused(HandlerMethod method, String message) {
        securityEvents.recordEvent(SecurityEvents.Type.DEMO_BLOCKED, SecurityEvents.operation(method));
        return new DemoBlockedException(message);
    }

    private static boolean matches(String demoUsername, String username) {
        return !demoUsername.isEmpty() && demoUsername.equals(username);
    }

    private static String trimmed(String value) {
        return value == null ? "" : value.trim();
    }

    /** A refusal already recorded as {@code DEMO_BLOCKED}, so not again as an access denial. */
    public static final class DemoBlockedException extends AccessDeniedException {
        private static final long serialVersionUID = 1L;

        DemoBlockedException(String message) {
            super(message);
        }
    }
}
