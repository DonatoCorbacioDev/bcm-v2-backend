/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.jwt.JwtAuthenticationFilter;
import com.donatodev.bcm_backend.service.AuditLogService;
import com.donatodev.bcm_backend.util.AuthenticatedUserUtils;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Makes refused abuse visible (OWASP API6): each refusal counts in the
 * {@code bcm.security.events} metric, is logged, and is kept in the audit log
 * for the weekly report ({@link SecurityReportService}).
 * <p>
 * The audit row is written in a transaction of its own: most refusals end in
 * an exception that rolls back the request's transaction, and the record of
 * the refusal must survive it. A flood is stored as one row per type, user
 * and address every {@link #THROTTLE}, so it can't fill the database; the
 * metric and the log still count every single event.
 */
@Component
public class SecurityEvents {

    private static final Logger logger = LoggerFactory.getLogger(SecurityEvents.class);
    private static final Pattern LINE_BREAKS = Pattern.compile("[\r\n]");

    static final Duration THROTTLE = Duration.ofMinutes(10);
    static final int MAX_TRACKED_KEYS = 10_000;
    static final String ENTITY_TYPE = "Security";

    /** What was refused. Volume events are stored at most once per {@link #THROTTLE}; rare ones always. */
    public enum Type {
        /** Too many sign-in, reset or registration requests from one address. */
        RATE_LIMITED("SECURITY_RATE_LIMITED", true),
        /** A user went over the per-minute budget of a costly endpoint. */
        COST_LIMITED("SECURITY_COST_LIMITED", true),
        /** A user went over the per-minute budget of changes (WriteBudgetLimiter). */
        WRITE_LIMITED("SECURITY_WRITE_LIMITED", true),
        /** The public demo account tried an action disabled for it. */
        DEMO_BLOCKED("SECURITY_DEMO_BLOCKED", true),
        /** An address asked for more registration codes than allowed. */
        REGISTRATION_CODE_REFUSED("SECURITY_REGISTRATION_CODE_REFUSED", true),
        /** A second payment of invoices already in a SEPA batch. */
        DUPLICATE_PAYMENT_REFUSED("SECURITY_DUPLICATE_PAYMENT_REFUSED", false),
        /** A SEPA payment to an IBAN other than the supplier's verified one. */
        SEPA_IBAN_MISMATCH_BLOCKED("SEPA_IBAN_MISMATCH_BLOCKED", false),
        /** A manager's SEPA payment that would set a supplier's first verified IBAN. */
        SEPA_UNVERIFIED_IBAN_REFUSED("SEPA_UNVERIFIED_IBAN_REFUSED", false),
        /**
         * A function or a record refused to the caller's role or account (OWASP
         * Authorization Cheat Sheet): repeated refusals are how a stolen account
         * or a curious colleague shows. Records of another organization answer
         * 404 and are not counted here, being indistinguishable from a stale link.
         */
        ACCESS_DENIED("SECURITY_ACCESS_DENIED", true),
        /**
         * A wrong password for an existing account (OWASP Authentication and Session Management Cheat Sheet: watch
         * suspicious sign-ins). A name that matches no account is not stored:
         * what was typed there is sometimes the password itself.
         */
        LOGIN_FAILED("SECURITY_LOGIN_FAILED", true),
        /** A wrong two-factor or recovery code after the right password. */
        MFA_FAILED("SECURITY_MFA_FAILED", true),
        /** An account locked by repeated failures; its owner is told by email. */
        ACCOUNT_LOCKED("SECURITY_ACCOUNT_LOCKED", false),
        /**
         * A session token that is not one of ours: a wrong signature, a
         * malformed token, another issuer (OWASP Logging Cheat Sheet: failed
         * authentication). An expired token is not counted: every session
         * shows one each time its access token lapses.
         */
        INVALID_TOKEN("SECURITY_INVALID_TOKEN", true),
        /** A refresh token presented again after it was rotated: a stolen session. */
        REFRESH_REUSE("SECURITY_REFRESH_REUSE", false),
        /**
         * An uploaded file refused as dangerous (OWASP File Upload Cheat Sheet):
         * recognised by the antivirus, or a PDF carrying active content.
         */
        UNSAFE_UPLOAD("SECURITY_UNSAFE_UPLOAD", false);

        private final String action;
        private final boolean throttled;

        Type(String action, boolean throttled) {
            this.action = action;
            this.throttled = throttled;
        }

        public String action() {
            return action;
        }
    }

    private final AuditLogService auditLogService;
    private final TransactionTemplate ownTransaction;
    private final MeterRegistry meters;
    private final Clock clock;
    private final Map<String, Instant> lastStored = new ConcurrentHashMap<>();

    @Autowired
    public SecurityEvents(AuditLogService auditLogService, PlatformTransactionManager transactions,
            MeterRegistry meters) {
        this(auditLogService, transactions, meters, Clock.systemUTC());
    }

    SecurityEvents(AuditLogService auditLogService, PlatformTransactionManager transactions,
            MeterRegistry meters, Clock clock) {
        this.auditLogService = auditLogService;
        this.ownTransaction = new TransactionTemplate(transactions);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.meters = meters;
        this.clock = clock;
    }

    /** Records a refusal by the current user (if any) from the current request's address. */
    public void recordEvent(Type type, String detail) {
        recordEvent(type, ENTITY_TYPE, null, detail);
    }

    /** As {@link #recordEvent(Type, String)}, about a given entity (the counterparty of a blocked payment). */
    public void recordEvent(Type type, String entityType, UUID entityId, String detail) {
        store(type, entityType, entityId, currentUsername(), TenantContext.get(), detail);
    }

    /**
     * Records an event found by the application itself, outside any request
     * (the recheck of stored files): about a given entity of a given organization.
     */
    public void recordAbout(Type type, String entityType, UUID entityId, UUID orgId, String detail) {
        store(type, entityType, entityId, null, orgId, detail);
    }

    /**
     * Records an event about an account before anyone is signed in (a failed
     * login, a lock, a replayed refresh token), from the current request's address.
     */
    public void recordFor(Type type, String username, UUID orgId, String detail) {
        store(type, ENTITY_TYPE, null, username, orgId, detail);
    }

    private void store(Type type, String entityType, UUID entityId, String username, UUID orgId, String detail) {
        String ip = currentIp();
        meters.counter("bcm.security.events", "type", type.name()).increment();
        if (logger.isWarnEnabled()) {
            logger.warn("Security event {}: user={} ip={} {}", type, oneLine(username), oneLine(ip), oneLine(detail));
        }
        if (type.throttled && !firstInWindow(type, username, ip)) {
            return;
        }
        String details = details(ip, detail);
        try {
            ownTransaction.executeWithoutResult(status -> auditLogService.save(
                    type.action(), entityType, entityId, username, orgId, details));
        } catch (RuntimeException e) {
            // The refusal itself must still happen: losing its record is the lesser harm.
            logger.warn("Could not store security event {}: {}", type, oneLine(e.getMessage()));
        }
    }

    /** The audit action of a new session, shown as "Accesso effettuato". */
    public static final String SIGN_IN = "SIGN_IN";

    /**
     * A new session in the organization's audit log, with the address it came
     * from: who signed in, and when, is what an admin looks for after a
     * suspicious access. The caller leaves out the public demo, which signs in
     * many times a day and would fill the log.
     */
    public void sessionOpened(Users user) {
        UUID orgId = user.getOrganization() == null ? null : user.getOrganization().getId();
        try {
            auditLogService.save(SIGN_IN, "User", user.getId(), user.getUsername(), orgId, details(currentIp(), null));
        } catch (RuntimeException e) {
            // The sign-in itself must still happen: losing its record is the lesser harm.
            logger.warn("Could not store sign-in of user {}: {}", oneLine(user.getUsername()), oneLine(e.getMessage()));
        }
    }

    /**
     * A session opened (OWASP Logging Cheat Sheet: successful authentication
     * too), as a log line for every account, the public demo included (the
     * audit row is {@link #sessionOpened}). {@code method} says what proved it:
     * "password", "totp", "totp-enrollment".
     */
    public static void signedIn(Users user, String method) {
        if (logger.isInfoEnabled()) {
            UUID orgId = user.getOrganization() == null ? null : user.getOrganization().getId();
            logger.info("Sign-in succeeded: user={} org={} ip={} method={}",
                    oneLine(user.getUsername()), orgId, oneLine(currentIp()), method);
        }
    }

    /** Records an authorization refusal of the given request: "GET /api/v1/users". */
    public void accessDenied(HttpServletRequest request) {
        recordEvent(Type.ACCESS_DENIED, request.getMethod() + " " + JwtAuthenticationFilter.loggablePath(request.getRequestURI()));
    }

    /** The refused endpoint, by name: "UserController.changeOwnPassword". */
    public static String operation(HandlerMethod method) {
        return method.getBeanType().getSimpleName() + "." + method.getMethod().getName();
    }

    /** The stored text: the address first, so the weekly report can group by it. */
    static String details(String ip, String detail) {
        String text = "ip=" + (ip == null ? "-" : ip) + (detail == null || detail.isBlank() ? "" : " | " + detail);
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    private boolean firstInWindow(Type type, String username, String ip) {
        Instant now = clock.instant();
        if (lastStored.size() > MAX_TRACKED_KEYS) {
            lastStored.clear();
        }
        String key = type.name() + '|' + username + '|' + ip;
        boolean[] first = {false};
        lastStored.compute(key, (k, previous) -> {
            if (previous == null || !previous.plus(THROTTLE).isAfter(now)) {
                first[0] = true;
                return now;
            }
            return previous;
        });
        return first[0];
    }

    private static String currentUsername() {
        String username = AuthenticatedUserUtils.getUsernameOrNull();
        return "anonymousUser".equals(username) ? null : username;
    }

    private static String currentIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest().getRemoteAddr();
        }
        return null;
    }

    private static String oneLine(String value) {
        return value == null ? "-" : LINE_BREAKS.matcher(value).replaceAll("_");
    }
}
