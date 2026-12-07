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
 * Remembers which deadline reminders went out (V66, V68), per channel, each
 * retried apart.
 * <p>
 * Email: an attempt is written before it is sent (a reminder that can't be
 * recorded is not sent) and its outcome after, each committing on its own. A
 * PENDING left by an earlier run means the outcome is unknown: the server
 * stopped, or the outcome couldn't be written, before or after the mail server
 * took it. It is sent again (decided 2026-12-07): a deadline reminder lost
 * costs more than the same email twice, which this can cause only in that case.
 * <p>
 * In-app: the notification and its record are one transaction, so it is
 * created exactly once, whatever fails.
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
        return lookup(key);
    }

    /** The row, in the caller's transaction (the writes below call this, not find). */
    private Optional<ContractReminder> lookup(Key key) {
        return repository.findByOrgIdAndContractIdAndKindAndTargetDateAndThresholdDays(
                key.orgId(), key.contractId(), key.kind(), key.targetDate(), key.thresholdDays());
    }

    /** No email to send: it went out, or it was tried too often. FAILED and PENDING are sent again. */
    public static boolean emailDone(ContractReminder reminder) {
        return reminder.getEmailStatus() == EmailStatus.SENT || reminder.getAttempts() >= MAX_ATTEMPTS;
    }

    /** No in-app notification to create: it was, or it was tried too often. */
    public static boolean appDone(ContractReminder reminder) {
        return reminder.getAppNotifiedAt() != null || reminder.getAttempts() >= MAX_ATTEMPTS;
    }

    /**
     * Writes an attempt before anything is sent. With {@code email}, the email
     * becomes PENDING: if its outcome is never written, the next run sends it again.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void startAttempt(Key key, boolean email) {
        ContractReminder reminder = lookup(key).orElseGet(() -> ContractReminder.builder()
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

    /** Writes how the email went: SENT with its time, or FAILED. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finishEmail(Key key, boolean sent) {
        ContractReminder reminder = recorded(key);
        reminder.setEmailStatus(sent ? EmailStatus.SENT : EmailStatus.FAILED);
        if (sent && reminder.getEmailSentAt() == null) {
            reminder.setEmailSentAt(Instant.now());
        }
        repository.save(reminder);
    }

    /**
     * Creates the in-app notification and records it in one transaction
     * (NotificationService writes in the caller's transaction): both are
     * saved or neither, so it can be retried without ever showing twice.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void notifyInApp(Key key, Runnable notification) {
        ContractReminder reminder = recorded(key);
        notification.run();
        reminder.setAppNotifiedAt(Instant.now());
        repository.save(reminder);
    }

    private ContractReminder recorded(Key key) {
        return lookup(key).orElseThrow(() -> new IllegalStateException("No attempt recorded for this reminder"));
    }
}
