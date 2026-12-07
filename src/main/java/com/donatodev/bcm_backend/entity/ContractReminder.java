/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.hibernate.annotations.UuidGenerator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One deadline reminder of one contract (V66, V68): whether its email and its
 * in-app notification went out, and how many times it was tried. Written by
 * ContractReminderLog.
 */
@Entity
@Table(name = "contract_reminders",
       uniqueConstraints = @UniqueConstraint(name = "uq_contract_reminder",
               columnNames = {"contract_id", "kind", "target_date", "threshold_days"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ContractReminder {

    /** Which date a reminder is about. */
    public enum Kind { EXPIRY, NOTICE_DEADLINE }

    /**
     * PENDING: handed to the mail server, outcome not recorded yet (or never,
     * if recording it failed: then it most likely went out).
     */
    public enum EmailStatus { PENDING, SENT, FAILED }

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "contract_id", nullable = false)
    private UUID contractId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 16)
    private Kind kind;

    /** The end date or the last day to give notice, as it was when reminded. */
    @Column(name = "target_date", nullable = false)
    private LocalDate targetDate;

    @Column(name = "threshold_days", nullable = false)
    private int thresholdDays;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Enumerated(EnumType.STRING)
    @Column(name = "email_status", nullable = false, length = 16)
    private EmailStatus emailStatus;

    @Column(name = "email_sent_at")
    private Instant emailSentAt;

    @Column(name = "app_notified_at")
    private Instant appNotifiedAt;

    @Column(name = "last_attempt_at", nullable = false)
    private Instant lastAttemptAt;
}
