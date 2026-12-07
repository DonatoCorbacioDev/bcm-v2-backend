/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.donatodev.bcm_backend.entity.ContractReminder;
import com.donatodev.bcm_backend.entity.ContractReminder.EmailStatus;
import com.donatodev.bcm_backend.repository.ContractReminderRepository;

/**
 * Remembers which deadline reminders went out (V66, V68), per channel: the
 * email and the in-app notification are retried apart. An attempt is written
 * before the email is sent and its outcome after, each committing on its own:
 * a reminder that can't be recorded is not sent, and one whose outcome
 * couldn't be recorded stays PENDING and is not sent again.
 */
@Service
public class ContractReminderLog {

    /** Once an hour from 9 to 18: a day of tries before giving up on a channel that keeps failing. */
    static final int MAX_ATTEMPTS = 10;

    /** One reminder: the contract, the date it is about, and the threshold (30, 14, 7 or 1). */
    public record Key(UUID orgId, UUID contractId, ContractReminder.Kind kind, LocalDate targetDate, int thresholdDays) {}

    private final ContractReminderRepository repository;

    public ContractReminderLog(ContractReminderRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Optional<ContractReminder> find(Key key) {
        return repository.findByOrgIdAndContractIdAndKindAndTargetDateAndThresholdDays(
                key.orgId(), key.contractId(), key.kind(), key.targetDate(), key.thresholdDays());
    }

    /** No email to send: it went out, its outcome is unknown (so most likely it went), or it failed too often. */
    public static boolean emailDone(ContractReminder reminder) {
        return reminder.getEmailStatus() != EmailStatus.FAILED || reminder.getAttempts() >= MAX_ATTEMPTS;
    }

    /**
     * No in-app notification to create: it was, it failed too often, or it
     * belongs to an attempt whose outcome couldn't be recorded (PENDING email),
     * which most likely created it.
     */
    public static boolean appDone(ContractReminder reminder) {
        return reminder.getAppNotifiedAt() != null || reminder.getAttempts() >= MAX_ATTEMPTS
                || reminder.getEmailStatus() == EmailStatus.PENDING;
    }

    /**
     * Writes an attempt before anything is sent. With {@code email}, the email
     * becomes PENDING: if its outcome is never written, it is not sent again.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void startAttempt(Key key, boolean email) {
        ContractReminder reminder = find(key).orElseGet(() -> ContractReminder.builder()
                .orgId(key.orgId()).contractId(key.contractId()).kind(key.kind())
                .targetDate(key.targetDate()).thresholdDays(key.thresholdDays())
                .build());
        reminder.setAttempts(reminder.getAttempts() + 1);
        reminder.setLastAttemptAt(Instant.now());
        if (email) {
            reminder.setEmailStatus(EmailStatus.PENDING);
        }
        repository.save(reminder);
    }

    /**
     * Writes how the attempt went.
     *
     * @param emailSent   true or false if the email was tried, null if it wasn't
     * @param appNotified true if the in-app notification was created in this attempt
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finishAttempt(Key key, Boolean emailSent, boolean appNotified) {
        ContractReminder reminder = find(key).orElseThrow(
                () -> new IllegalStateException("No attempt recorded for this reminder"));
        Instant now = Instant.now();
        if (emailSent != null) {
            reminder.setEmailStatus(emailSent ? EmailStatus.SENT : EmailStatus.FAILED);
            if (emailSent && reminder.getEmailSentAt() == null) {
                reminder.setEmailSentAt(now);
            }
        }
        if (appNotified && reminder.getAppNotifiedAt() == null) {
            reminder.setAppNotifiedAt(now);
        }
        repository.save(reminder);
    }
}
