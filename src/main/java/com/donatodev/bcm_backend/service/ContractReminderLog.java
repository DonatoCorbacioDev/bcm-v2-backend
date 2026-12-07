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
import com.donatodev.bcm_backend.repository.ContractReminderRepository;

/**
 * Remembers which deadline reminders went out (V66). Each write commits on its
 * own, right after the email: a later failure in the same run must not make a
 * sent reminder look unsent, or it would go out again an hour later.
 */
@Service
public class ContractReminderLog {

    /** Once an hour from 9 to 18: a day of tries before giving up on an address that keeps failing. */
    static final int MAX_EMAIL_ATTEMPTS = 10;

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

    /** Nothing left to do: the email went out, or it failed too many times. */
    public static boolean isSettled(ContractReminder reminder) {
        return reminder.getEmailSentAt() != null || reminder.getAttempts() >= MAX_EMAIL_ATTEMPTS;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAttempt(Key key, boolean emailSent) {
        Instant now = Instant.now();
        ContractReminder reminder = find(key).orElseGet(() -> ContractReminder.builder()
                .orgId(key.orgId()).contractId(key.contractId()).kind(key.kind())
                .targetDate(key.targetDate()).thresholdDays(key.thresholdDays())
                .build());
        reminder.setAttempts(reminder.getAttempts() + 1);
        reminder.setLastAttemptAt(now);
        if (emailSent && reminder.getEmailSentAt() == null) {
            reminder.setEmailSentAt(now);
        }
        repository.save(reminder);
    }
}
