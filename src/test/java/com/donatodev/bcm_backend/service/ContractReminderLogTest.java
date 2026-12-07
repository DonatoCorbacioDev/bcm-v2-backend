/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.donatodev.bcm_backend.entity.ContractReminder;
import com.donatodev.bcm_backend.entity.ContractReminder.EmailStatus;
import com.donatodev.bcm_backend.entity.ContractReminder.Kind;
import com.donatodev.bcm_backend.repository.ContractReminderRepository;

@ExtendWith(MockitoExtension.class)
@DisplayName("ContractReminderLog: which deadline reminders went out, per channel")
class ContractReminderLogTest {

    private static final LocalDate DEADLINE = LocalDate.of(2027, Month.MARCH, 31);
    private static final ContractReminderLog.Key KEY =
            new ContractReminderLog.Key(uid(1), uid(2), Kind.NOTICE_DEADLINE, DEADLINE, 7);

    @Mock private ContractReminderRepository repository;
    @InjectMocks private ContractReminderLog log;

    private void found(ContractReminder reminder) {
        when(repository.findByOrgIdAndContractIdAndKindAndTargetDateAndThresholdDays(
                uid(1), uid(2), Kind.NOTICE_DEADLINE, DEADLINE, 7)).thenReturn(Optional.ofNullable(reminder));
    }

    @Test
    @DisplayName("The first attempt writes the reminder with its key, one attempt and the email PENDING")
    void firstAttempt() {
        found(null);

        log.startAttempt(KEY, true);

        ArgumentCaptor<ContractReminder> saved = ArgumentCaptor.forClass(ContractReminder.class);
        verify(repository).save(saved.capture());
        ContractReminder r = saved.getValue();
        assertEquals(uid(1), r.getOrgId());
        assertEquals(uid(2), r.getContractId());
        assertEquals(Kind.NOTICE_DEADLINE, r.getKind());
        assertEquals(DEADLINE, r.getTargetDate());
        assertEquals(7, r.getThresholdDays());
        assertEquals(1, r.getAttempts());
        assertEquals(EmailStatus.PENDING, r.getEmailStatus());
        assertNotNull(r.getLastAttemptAt());
    }

    @Test
    @DisplayName("An attempt for the in-app notification alone leaves the email's status as it was")
    void appOnlyAttempt() {
        ContractReminder row = ContractReminder.builder().attempts(1).emailStatus(EmailStatus.SENT).build();
        found(row);

        log.startAttempt(KEY, false);

        assertEquals(2, row.getAttempts());
        assertEquals(EmailStatus.SENT, row.getEmailStatus());
    }

    @Test
    @DisplayName("The email's outcome: failed without a time, sent with one, kept on a stray second success")
    void finishEmail() {
        ContractReminder row = ContractReminder.builder().attempts(1).emailStatus(EmailStatus.PENDING).build();
        found(row);

        log.finishEmail(KEY, false);
        assertEquals(EmailStatus.FAILED, row.getEmailStatus());
        assertNull(row.getEmailSentAt());

        log.finishEmail(KEY, true);
        assertEquals(EmailStatus.SENT, row.getEmailStatus());
        Instant sent = row.getEmailSentAt();
        assertNotNull(sent);

        log.finishEmail(KEY, true);
        assertSame(sent, row.getEmailSentAt());
    }

    @Test
    @DisplayName("The in-app notification is created and recorded together; if it fails, nothing is recorded")
    void notifyInApp() {
        ContractReminder row = ContractReminder.builder().attempts(1).emailStatus(EmailStatus.SENT).build();
        found(row);

        assertThrows(IllegalStateException.class,
                () -> log.notifyInApp(KEY, () -> { throw new IllegalStateException("down"); }));
        assertNull(row.getAppNotifiedAt());
        verify(repository, never()).save(row);

        Runnable notification = mock(Runnable.class);
        log.notifyInApp(KEY, notification);
        verify(notification).run();
        assertNotNull(row.getAppNotifiedAt());
        verify(repository).save(row);
    }

    @Test
    @DisplayName("An outcome without its attempt is an error, not a new row")
    void finishWithoutStart() {
        found(null);

        assertThrows(IllegalStateException.class, () -> log.finishEmail(KEY, true));
        assertThrows(IllegalStateException.class, () -> log.notifyInApp(KEY, () -> { }));
    }

    @Test
    @DisplayName("Email done once sent or after 10 tries, PENDING sent again; in-app done once created or after 10")
    void done() {
        assertTrue(ContractReminderLog.emailDone(ContractReminder.builder().attempts(1).emailStatus(EmailStatus.SENT).build()));
        assertFalse(ContractReminderLog.emailDone(ContractReminder.builder().attempts(1).emailStatus(EmailStatus.PENDING).build()));
        assertFalse(ContractReminderLog.emailDone(ContractReminder.builder().attempts(1).emailStatus(EmailStatus.FAILED).build()));
        assertTrue(ContractReminderLog.emailDone(ContractReminder.builder()
                .attempts(ContractReminderLog.MAX_ATTEMPTS).emailStatus(EmailStatus.FAILED).build()));

        assertTrue(ContractReminderLog.appDone(ContractReminder.builder().attempts(1).appNotifiedAt(Instant.EPOCH).build()));
        assertFalse(ContractReminderLog.appDone(ContractReminder.builder().attempts(1).emailStatus(EmailStatus.FAILED).build()));
        assertFalse(ContractReminderLog.appDone(ContractReminder.builder().attempts(1).emailStatus(EmailStatus.PENDING).build()));
        assertTrue(ContractReminderLog.appDone(ContractReminder.builder().attempts(ContractReminderLog.MAX_ATTEMPTS).build()));
    }

    @Test
    @DisplayName("find asks for this reminder of this contract in this organization")
    void find() {
        ContractReminder row = ContractReminder.builder().attempts(1).build();
        found(row);

        assertSame(row, log.find(KEY).orElseThrow());
    }
}
