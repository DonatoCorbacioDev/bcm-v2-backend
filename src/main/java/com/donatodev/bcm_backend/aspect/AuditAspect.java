/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.aspect;

import java.util.UUID;
import java.lang.reflect.Method;
import java.util.Locale;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.service.AuditLogService;

import lombok.extern.slf4j.Slf4j;

@Aspect
@Component
@Slf4j
public class AuditAspect {

    private static final String CRLF_REGEX = "[\r\n]";

    private final AuditLogService auditLogService;

    public AuditAspect(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    @Around("(execution(public * com.donatodev.bcm_backend.service.*Service.create*(..)) || " +
            "execution(public * com.donatodev.bcm_backend.service.*Service.update*(..)) || " +
            "execution(public * com.donatodev.bcm_backend.service.*Service.delete*(..))) && " +
            "!target(com.donatodev.bcm_backend.service.LocalStorageService) && " +
            // A new session is recorded as a sign-in by SecurityEvents.sessionOpened, with its user.
            "!target(com.donatodev.bcm_backend.service.RefreshTokenService)")
    public Object auditServiceMethod(ProceedingJoinPoint joinPoint) throws Throwable {
        Object result = joinPoint.proceed();

        try {
            String methodName = joinPoint.getSignature().getName();
            String className = joinPoint.getTarget().getClass().getSimpleName();
            String action = inferAction(methodName);
            String entityType = inferEntityType(className);
            UUID entityId = extractEntityId(result, joinPoint.getArgs());
            String username = getCurrentUsername();
            UUID orgId = TenantContext.get();
            String details = className + "." + methodName + (entityId != null ? "#" + entityId : "");

            auditLogService.save(action, entityType, entityId, username, orgId, details);
        } catch (Exception e) {
            log.warn("Failed to persist audit log entry: {}", safeMessage(e));
        }

        return result;
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null ? null : message.replaceAll(CRLF_REGEX, "_");
    }

    private String inferAction(String methodName) {
        if (methodName.startsWith("create")) return "CREATE";
        if (methodName.startsWith("update")) return "UPDATE";
        if (methodName.startsWith("delete")) return "DELETE";
        return methodName.toUpperCase(Locale.ROOT);
    }

    private String inferEntityType(String className) {
        return className.replace("Service", "").replace("Impl", "");
    }

    private UUID extractEntityId(Object result, Object[] args) {
        if (result != null) {
            try {
                Method idMethod = result.getClass().getMethod("id");
                Object value = idMethod.invoke(result);
                if (value instanceof UUID uuid) return uuid;
            } catch (ReflectiveOperationException e) {
                // DTO does not expose id() — try getId() below
            }
            try {
                Method getIdMethod = result.getClass().getMethod("getId");
                Object value = getIdMethod.invoke(result);
                if (value instanceof UUID uuid) return uuid;
            } catch (ReflectiveOperationException e) {
                // entity does not expose getId() — id will be null in audit log
            }
        }
        // Fallback: last UUID argument — methods follow a (containerId, entityId) convention,
        // e.g. deleteInvoice(contractId, invoiceId), so the entity's own id comes last.
        for (int i = args.length - 1; i >= 0; i--) {
            if (args[i] instanceof UUID id) return id;
        }
        return null;
    }

    private String getCurrentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            return null;
        }
        return auth.getName();
    }
}
