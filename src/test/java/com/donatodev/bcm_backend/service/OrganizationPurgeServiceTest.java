/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The decisions of the deletion job, with the database mocked. What the SQL
 * actually removes is checked against real MySQL in OrganizationPurgeIT.
 */
@DisplayName("Unit Test: OrganizationPurgeService")
class OrganizationPurgeServiceTest {

    private static final UUID ORG = uid(42);
    /** The numeric id the organization had before V55: its old file folder. */
    private static final Long LEGACY_ID = 42L;

    private JdbcTemplate jdbc;
    private LocalStorageService storage;
    private IEmailService emailService;
    private AuditLogService auditLogService;
    private OrganizationPurgeService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        storage = mock(LocalStorageService.class);
        emailService = mock(IEmailService.class);
        auditLogService = mock(AuditLogService.class);
        service = new OrganizationPurgeService(jdbc, mock(PlatformTransactionManager.class), storage, emailService,
                auditLogService);
    }

    /** The row the job locks, with the given schedule and plan. */
    private void organization(LocalDateTime scheduledFor, String tier, String stripeCustomer) {
        organization(scheduledFor, tier, stripeCustomer, LEGACY_ID);
    }

    /** Same, with the given pre-V55 id: null for an organization created after V55. */
    private void organization(LocalDateTime scheduledFor, String tier, String stripeCustomer, Long legacyId) {
        Map<String, Object> row = new HashMap<>();
        row.put("name", "Acme S.r.l.");
        row.put("deletion_scheduled_for", scheduledFor == null ? null : Timestamp.valueOf(scheduledFor));
        row.put("subscription_tier", tier);
        row.put("stripe_customer_id", stripeCustomer);
        row.put("legacy_id", legacyId);
        when(jdbc.queryForList(contains("FOR UPDATE"), eq(ORG.toString()))).thenReturn(List.of(row));
        when(jdbc.queryForList(contains("SELECT DISTINCT m.email"), eq(String.class), eq(ORG.toString())))
                .thenReturn(List.of("admin@acme.test"));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(ORG.toString()))).thenReturn(3);
        pendingFiles(ORG, legacyId);
    }

    /** The row organization_file_purges holds for a deleted organization whose files are still there. */
    private void pendingFiles(UUID orgId, Long legacyId) {
        Map<String, Object> row = new HashMap<>();
        row.put("legacy_id", legacyId);
        row.put("organization_name", "Acme S.r.l.");
        row.put("admin_emails", "admin@acme.test");
        when(jdbc.queryForList(contains("FROM organization_file_purges WHERE"), eq(orgId.toString())))
                .thenReturn(List.of(row));
    }

    private void due(UUID... ids) {
        when(jdbc.queryForList(startsWith("SELECT id FROM organizations"), eq(String.class), any(Timestamp.class)))
                .thenReturn(java.util.Arrays.stream(ids).map(UUID::toString).toList());
    }

    @Test
    @DisplayName("Deletes the rows in order, then the files, then emails the admins and writes a nameless audit row")
    void deletesDueOrganization() {
        due(ORG);
        organization(LocalDateTime.now().minusDays(1), "FREE", null);
        when(storage.deleteOrganizationFiles(ORG, LEGACY_ID)).thenReturn(5);

        assertThat(service.purgeDueOrganizations()).isEqualTo(1);

        InOrder order = inOrder(jdbc, storage, emailService);
        for (String statement : OrganizationPurgeService.DELETE_STATEMENTS) {
            order.verify(jdbc).update(statement, ORG.toString());
        }
        order.verify(jdbc).update(startsWith("INSERT INTO organization_file_purges"), eq(ORG.toString()), eq(LEGACY_ID),
                eq("Acme S.r.l."), eq("admin@acme.test"), any(Timestamp.class));
        order.verify(storage).deleteOrganizationFiles(ORG, LEGACY_ID);
        order.verify(jdbc).update("DELETE FROM organization_file_purges WHERE purged_org_id = ?", ORG.toString());
        order.verify(emailService).sendOrganizationDeleted("admin@acme.test", "Acme S.r.l.");
        verify(auditLogService).save("ORGANIZATION_DELETED", "Organization", ORG, "system", ORG,
                "Organization deleted as scheduled: 3 contracts, 3 users");
    }

    @Test
    @DisplayName("An organization created after V55 has no legacy id: only its UUID folder is removed")
    void deletesOrganizationWithoutLegacyId() {
        due(ORG);
        organization(LocalDateTime.now().minusDays(1), "FREE", null, null);

        assertThat(service.purgeDueOrganizations()).isEqualTo(1);

        verify(storage).deleteOrganizationFiles(ORG, null);
    }

    @Test
    @DisplayName("The organizations row is the last one deleted")
    void organizationRowGoesLast() {
        List<String> statements = OrganizationPurgeService.DELETE_STATEMENTS;
        assertThat(statements.get(statements.size() - 1)).isEqualTo("DELETE FROM organizations WHERE id = ?");
        assertThat(statements.indexOf("DELETE FROM users WHERE organization_id = ?"))
                .isLessThan(statements.indexOf("DELETE FROM managers WHERE organization_id = ?"));
        assertThat(statements).noneMatch(s -> s.contains("terms_acceptances"));
    }

    @Test
    @DisplayName("Does nothing when no organization is due")
    void nothingDue() {
        due();

        assertThat(service.purgeDueOrganizations()).isZero();

        verify(jdbc, never()).update(anyString(), any(UUID.class));
    }

    @Test
    @DisplayName("Skips an organization deleted or cancelled meanwhile, or not due any more")
    void skipsWhatChangedMeanwhile() {
        when(jdbc.queryForList(contains("FOR UPDATE"), eq(ORG.toString()))).thenReturn(List.of());
        assertThat(service.purge(ORG)).isFalse();

        organization(null, "FREE", null);
        assertThat(service.purge(ORG)).isFalse();

        organization(LocalDateTime.now().plusDays(1), "FREE", null);
        assertThat(service.purge(ORG)).isFalse();

        verify(jdbc, never()).update(anyString(), any(UUID.class));
        verify(storage, never()).deleteOrganizationFiles(any(UUID.class), any());
    }

    @Test
    @DisplayName("Skips an organization that has a Stripe-paid plan again, deletes one granted by hand")
    void paidPlan() {
        organization(LocalDateTime.now().minusDays(1), "PRO", "cus_123");
        assertThat(service.purge(ORG)).isFalse();
        verify(jdbc, never()).update(anyString(), any(UUID.class));

        organization(LocalDateTime.now().minusDays(1), "PRO", null);
        assertThat(service.purge(ORG)).isTrue();
    }

    @Test
    @DisplayName("A failed organization doesn't stop the next one")
    void failureDoesNotStopTheOthers() {
        due(uid(7), ORG);
        when(jdbc.queryForList(contains("FOR UPDATE"), eq(uid(7).toString()))).thenThrow(new IllegalStateException("db down"));
        organization(LocalDateTime.now().minusDays(1), "FREE", null);

        assertThat(service.purgeDueOrganizations()).isEqualTo(1);

        verify(storage).deleteOrganizationFiles(ORG, LEGACY_ID);
        verify(storage, never()).deleteOrganizationFiles(eq(uid(7)), any());
    }

    @Test
    @DisplayName("Files failing after the commit: deleted, but no 'complete' email, and kept for the next night")
    void fileFailureWaitsForTheRetry() {
        organization(LocalDateTime.now().minusDays(1), "FREE", null);
        when(storage.deleteOrganizationFiles(ORG, LEGACY_ID)).thenThrow(new IllegalStateException("disk"));

        assertThat(service.purge(ORG)).isTrue();

        verify(jdbc).update(startsWith("UPDATE organization_file_purges SET attempts = attempts + 1"),
                any(Timestamp.class), eq(ORG.toString()));
        verify(jdbc, never()).update("DELETE FROM organization_file_purges WHERE purged_org_id = ?", ORG.toString());
        verify(emailService, never()).sendOrganizationDeleted(anyString(), anyString());
    }

    @Test
    @DisplayName("A failed confirmation email doesn't bring the deletion back to the queue")
    void emailFailureStillCompletes() {
        organization(LocalDateTime.now().minusDays(1), "FREE", null);
        doThrow(new IllegalStateException("smtp")).when(emailService).sendOrganizationDeleted(anyString(), anyString());

        assertThat(service.purge(ORG)).isTrue();

        verify(jdbc).update("DELETE FROM organization_file_purges WHERE purged_org_id = ?", ORG.toString());
    }

    @Test
    @DisplayName("The next night removes the files left behind, then sends the email; a failing one doesn't stop the others")
    void retriesLeftoverFiles() {
        UUID stuck = uid(8);
        when(jdbc.queryForList(startsWith("SELECT purged_org_id FROM organization_file_purges"), eq(String.class)))
                .thenReturn(List.of(stuck.toString(), ORG.toString()));
        pendingFiles(stuck, null);
        pendingFiles(ORG, LEGACY_ID);
        when(storage.deleteOrganizationFiles(stuck, null)).thenThrow(new IllegalStateException("disk"));
        due();

        service.purgeDueOrganizations();

        verify(storage).deleteOrganizationFiles(ORG, LEGACY_ID);
        verify(jdbc).update("DELETE FROM organization_file_purges WHERE purged_org_id = ?", ORG.toString());
        verify(emailService, times(1)).sendOrganizationDeleted("admin@acme.test", "Acme S.r.l.");
    }

    @Test
    @DisplayName("Nothing pending: nothing to remove; no admin left: no email")
    void nothingPendingOrNoAdmin() {
        assertThat(service.removeFiles(ORG)).isTrue();
        verify(storage, never()).deleteOrganizationFiles(any(UUID.class), any());

        Map<String, Object> row = new HashMap<>();
        row.put("legacy_id", null);
        row.put("organization_name", "Acme S.r.l.");
        row.put("admin_emails", "");
        when(jdbc.queryForList(contains("FROM organization_file_purges WHERE"), eq(ORG.toString()))).thenReturn(List.of(row));
        assertThat(service.removeFiles(ORG)).isTrue();

        row.put("admin_emails", null);
        assertThat(service.removeFiles(ORG)).isTrue();
        verify(emailService, never()).sendOrganizationDeleted(anyString(), anyString());
    }

    @Test
    @DisplayName("A retry that can't even read its row is logged and the others go on")
    void unreadableRetry() {
        when(jdbc.queryForList(startsWith("SELECT purged_org_id FROM organization_file_purges"), eq(String.class)))
                .thenReturn(List.of(uid(8).toString(), ORG.toString()));
        when(jdbc.queryForList(contains("FROM organization_file_purges WHERE"), eq(uid(8).toString())))
                .thenThrow(new IllegalStateException("db down"));
        pendingFiles(ORG, LEGACY_ID);

        service.retryFileRemovals();

        verify(storage).deleteOrganizationFiles(ORG, LEGACY_ID);
    }

    @Test
    @DisplayName("Counts a skipped organization as not deleted, and a count the database returns empty as zero")
    void skippedAndEmptyCounts() {
        due(ORG);
        when(jdbc.queryForList(contains("FOR UPDATE"), eq(ORG.toString()))).thenReturn(List.of());
        assertThat(service.purgeDueOrganizations()).isZero();

        organization(LocalDateTime.now().minusDays(1), "FREE", null);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(ORG.toString()))).thenReturn(null);
        assertThat(service.purge(ORG)).isTrue();
        verify(auditLogService).save(anyString(), anyString(), eq(ORG), anyString(), eq(ORG),
                contains("0 contracts, 0 users"));
    }
}
