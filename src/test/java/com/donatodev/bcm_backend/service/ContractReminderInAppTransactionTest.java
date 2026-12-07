/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import com.donatodev.bcm_backend.entity.ContractReminder;
import com.donatodev.bcm_backend.entity.NotificationType;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.repository.ContractReminderRepository;
import com.donatodev.bcm_backend.repository.NotificationRepository;
import com.donatodev.bcm_backend.repository.OrganizationRepository;
import com.donatodev.bcm_backend.repository.RolesRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

/**
 * With real transactions: the in-app notification of a reminder and its
 * record commit together or not at all, so a retry never shows it twice.
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("ContractReminderLog.notifyInApp: notification and record in one transaction")
class ContractReminderInAppTransactionTest {

    @Autowired private ContractReminderLog reminderLog;
    @Autowired private NotificationService notificationService;
    @Autowired private ContractReminderRepository reminders;
    @Autowired private NotificationRepository notifications;
    @Autowired private OrganizationRepository organizations;
    @Autowired private RolesRepository roles;
    @Autowired private UsersRepository users;

    private Organization org;
    private Users user;

    @AfterEach
    void cleanUp() {
        reminders.deleteAll(reminders.findAll().stream().filter(r -> org != null && org.getId().equals(r.getOrgId())).toList());
        notifications.deleteAll(notifications.findAll().stream().filter(n -> org != null && org.getId().equals(n.getOrgId())).toList());
        if (user != null) {
            users.delete(user);
        }
        if (org != null) {
            organizations.delete(org);
        }
    }

    private long notificationsOfTheOrg() {
        return notifications.findAll().stream().filter(n -> org.getId().equals(n.getOrgId())).count();
    }

    @Test
    @DisplayName("A failure after the notification is written rolls both back; the retry writes both once")
    void notificationAndRecordTogether() {
        org = organizations.save(Organization.builder().name("Reminder test").slug(UUID.randomUUID().toString()).build());
        Roles role = roles.findByRole("MANAGER").orElseGet(() -> roles.save(Roles.builder().role("MANAGER").build()));
        user = users.save(Users.builder().organization(org).username(UUID.randomUUID().toString())
                .passwordHash("test-password").verified(true).role(role).build());
        ContractReminderLog.Key key = new ContractReminderLog.Key(org.getId(), UUID.randomUUID(),
                ContractReminder.Kind.EXPIRY, LocalDate.now().plusDays(7), 7);
        reminderLog.startAttempt(key, true);
        Runnable notify = () -> notificationService.createForUser(user.getId(), org.getId(),
                "Contratto in scadenza", "Contratto X scade tra 7 giorni (Y)", NotificationType.WARNING);

        assertThrows(IllegalStateException.class, () -> reminderLog.notifyInApp(key, () -> {
            notify.run();
            throw new IllegalStateException("failure after the notification was written");
        }));

        assertThat(notificationsOfTheOrg()).isZero();
        assertThat(reminderLog.find(key).orElseThrow().getAppNotifiedAt()).isNull();

        reminderLog.notifyInApp(key, notify);

        assertThat(notificationsOfTheOrg()).isOne();
        assertThat(reminderLog.find(key).orElseThrow().getAppNotifiedAt()).isNotNull();
    }
}
