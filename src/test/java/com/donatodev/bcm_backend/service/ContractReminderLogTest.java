/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.donatodev.bcm_backend.entity.ContractReminder;
import com.donatodev.bcm_backend.entity.ContractReminder.Kind;
import com.donatodev.bcm_backend.repository.ContractReminderRepository;

@ExtendWith(MockitoExtension.class)
@DisplayName("ContractReminderLog: which deadline reminders went out")
class ContractReminderLogTest {

    private static final LocalDate DEADLINE = LocalDate.of(2027, 3, 31);
    private static final ContractReminderLog.Key KEY =
            new ContractReminderLog.Key(uid(1), uid(2), Kind.NOTICE_DEADLINE, DEADLINE, 7);

    @Mock private ContractReminderRepository repository;
    @InjectMocks private ContractReminderLog log;

    private void found(ContractReminder reminder) {
        when(repository.findByOrgIdAndContractIdAndKindAndTargetDateAndThresholdDays(
                uid(1), uid(2), Kind.NOTICE_DEADLINE, DEADLINE, 7)).thenReturn(Optional.ofNullable(reminder));
    }

    @Test
    @DisplayName("The first try writes the reminder with its key, one attempt and when the email went out")
    void firstTry() {
        found(null);

        log.recordAttempt(KEY, true);

        ArgumentCaptor<ContractReminder> saved = ArgumentCaptor.forClass(ContractReminder.class);
        verify(repository).save(saved.capture());
        ContractReminder r = saved.getValue();
        assertEquals(uid(1), r.getOrgId());
        assertEquals(uid(2), r.getContractId());
        assertEquals(Kind.NOTICE_DEADLINE, r.getKind());
        assertEquals(DEADLINE, r.getTargetDate());
        assertEquals(7, r.getThresholdDays());
        assertEquals(1, r.getAttempts());
        assertNotNull(r.getEmailSentAt());
        assertNotNull(r.getLastAttemptAt());
    }

    @Test
    @DisplayName("A failed try counts, without a sent time; a later success adds it to the same row")
    void retry() {
        ContractReminder row = ContractReminder.builder().attempts(1).lastAttemptAt(Instant.EPOCH).build();
        found(row);

        log.recordAttempt(KEY, false);
        assertEquals(2, row.getAttempts());
        assertEquals(null, row.getEmailSentAt());

        log.recordAttempt(KEY, true);
        assertEquals(3, row.getAttempts());
        assertNotNull(row.getEmailSentAt());
        verify(repository, org.mockito.Mockito.times(2)).save(row);
    }

    @Test
    @DisplayName("The time it went out is kept: a stray second success doesn't move it")
    void keepsTheFirstSentTime() {
        Instant sent = Instant.parse("2027-03-24T09:00:00Z");
        ContractReminder row = ContractReminder.builder().attempts(1).emailSentAt(sent).build();
        found(row);

        log.recordAttempt(KEY, true);

        assertSame(sent, row.getEmailSentAt());
    }

    @Test
    @DisplayName("Settled once sent, or after 10 tries; open before")
    void settled() {
        assertTrue(ContractReminderLog.isSettled(ContractReminder.builder().attempts(1).emailSentAt(Instant.EPOCH).build()));
        assertTrue(ContractReminderLog.isSettled(ContractReminder.builder().attempts(ContractReminderLog.MAX_EMAIL_ATTEMPTS).build()));
        assertFalse(ContractReminderLog.isSettled(ContractReminder.builder().attempts(ContractReminderLog.MAX_EMAIL_ATTEMPTS - 1).build()));
    }

    @Test
    @DisplayName("find asks for this reminder of this contract in this organization")
    void find() {
        ContractReminder row = ContractReminder.builder().attempts(1).build();
        found(row);

        assertSame(row, log.find(KEY).orElseThrow());
    }
}
