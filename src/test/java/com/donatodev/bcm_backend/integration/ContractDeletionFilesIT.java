/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;

import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.Month;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.entity.BusinessAreas;
import com.donatodev.bcm_backend.entity.ContractDocument;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.SepaPaymentBatch;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.jwt.JwtUtils;
import com.donatodev.bcm_backend.service.ContractService;
import com.donatodev.bcm_backend.service.LocalStorageService;
import com.donatodev.bcm_backend.service.StoredFileDeletions;
import com.donatodev.bcm_backend.support.AbstractMySQLIntegrationTest;
import com.donatodev.bcm_backend.support.TestTenant;

import jakarta.persistence.EntityManager;

/**
 * Deleting a whole contract on MySQL (Codex review 6): the database removes
 * its documents, invoices and SEPA files with it (ON DELETE CASCADE); the
 * files on disk go too, after the commit, and stay when it rolls back.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Deleting a contract removes its stored files (MySQL)")
class ContractDeletionFilesIT extends AbstractMySQLIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private EntityManager em;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtUtils jwt;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private LocalStorageService storage;
    @Autowired private ContractService contractService;
    @Autowired private StoredFileDeletions fileDeletions;

    private UUID orgId;
    private UUID contractId;
    private String adminToken;
    private List<String> paths;

    @BeforeEach
    void seed() {
        TenantContext.clear();
        TestTenant.clear();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            Organization org = save(Organization.builder().name("Deletion").slug(UUID.randomUUID().toString()).build());
            orgId = org.getId();
            String name = UUID.randomUUID().toString();
            Roles role = em.createQuery("select r from Roles r where r.role = 'ADMIN'", Roles.class)
                    .getResultList().stream().findFirst().orElseGet(() -> save(Roles.builder().role("ADMIN").build()));
            Managers profile = save(Managers.builder().organization(org).firstName("Anna").lastName("Verdi")
                    .email(name + "@example.com").build());
            Users admin = save(Users.builder().organization(org).manager(profile).role(role).username(name)
                    .passwordHash("test-hash").verified(true).build());
            BusinessAreas area = save(BusinessAreas.builder().organization(org).name(name).build());
            Counterparty supplier = save(Counterparty.builder().organization(org).name("Fornitore")
                    .type(CounterpartyType.SUPPLIER).build());
            Contracts contract = save(Contracts.builder().organization(org).businessArea(area).counterparty(supplier)
                    .manager(profile).contractNumber(name).startDate(LocalDate.of(2026, Month.JANUARY, 1))
                    .endDate(LocalDate.of(2026, Month.DECEMBER, 31)).status(ContractStatus.DRAFT).build());
            contractId = contract.getId();
            adminToken = jwt.generateTokenFromUser(admin);

            byte[] content = "test file".getBytes(StandardCharsets.UTF_8);
            String pdf = storage.storeDocument(orgId, contractId, content);
            String xml = storage.storeInvoice(orgId, contractId, content);
            String sepa = storage.storeSepaPayment(orgId, contractId, content);
            paths = List.of(pdf, xml, sepa);
            save(ContractDocument.builder().contract(contract).orgId(orgId).storagePath(pdf).fileName("a.pdf")
                    .fileSize((long) content.length).contentType("application/pdf").versionNumber(1).build());
            save(ElectronicInvoice.builder().contract(contract).orgId(orgId).storagePath(xml).fileName("a.xml")
                    .fileSize((long) content.length).contentType("application/xml").build());
            save(SepaPaymentBatch.builder().contract(contract).orgId(orgId).messageId("MSG-" + name.substring(0, 8))
                    .executionDate(LocalDate.of(2026, Month.MARCH, 1)).totalAmount(new BigDecimal("10.00"))
                    .currency("EUR").numberOfTransactions(1).storagePath(sepa).fileName("sepa.xml").build());
        });
    }

    @AfterEach
    void clean() {
        TenantContext.clear();
        String org = orgId.toString();
        for (String path : paths) {
            jdbc.update("DELETE FROM pending_file_deletions WHERE storage_path = ?", path);
            if (onDisk(path)) {
                storage.deleteDocument(path);
            }
        }
        for (String table : List.of("contract_documents", "electronic_invoices", "sepa_payment_batches")) {
            jdbc.update("DELETE FROM " + table + " WHERE org_id = ?", org);
        }
        jdbc.update("DELETE FROM contract_history WHERE contract_id IN (SELECT id FROM contracts WHERE organization_id = ?)", org);
        jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", org);
        for (String table : List.of("contracts", "users", "managers", "counterparties", "business_areas")) {
            jdbc.update("DELETE FROM " + table + " WHERE organization_id = ?", org);
        }
        jdbc.update("DELETE FROM organizations WHERE id = ?", org);
    }

    private <T> T save(T value) {
        em.persist(value);
        return value;
    }

    private boolean onDisk(String path) {
        try {
            storage.readDocument(path);
            return true;
        } catch (UncheckedIOException e) {
            return false;
        }
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE org_id = ?", Integer.class, orgId.toString());
    }

    private int pending() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM pending_file_deletions WHERE storage_path IN (?, ?, ?)",
                Integer.class, paths.toArray());
    }

    @Test
    @DisplayName("DELETE /contracts/{id}: 204, the rows and all three files are gone, nothing left pending")
    void deletingAContractRemovesItsFiles() throws Exception {
        assertThat(paths).allMatch(this::onDisk);

        int status = mvc.perform(delete("/contracts/" + contractId).header("Authorization", "Bearer " + adminToken))
                .andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(204);
        assertThat(rows("contract_documents") + rows("electronic_invoices") + rows("sepa_payment_batches")).isZero();
        assertThat(paths).noneMatch(this::onDisk);
        assertThat(pending()).isZero();
    }

    @Test
    @DisplayName("A deletion that rolls back keeps the contract, its rows and its files, and records nothing")
    void rolledBackDeletionKeepsEverything() {
        TenantContext.set(orgId);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            contractService.deleteContract(contractId);
            tx.setRollbackOnly();
        });
        TenantContext.clear();

        assertThat(rows("contract_documents") + rows("electronic_invoices") + rows("sepa_payment_batches")).isEqualTo(3);
        assertThat(paths).allMatch(this::onDisk);
        assertThat(pending()).isZero();
    }

    @Test
    @DisplayName("The nightly job on MySQL: a file recorded but not yet removed goes, its record too")
    void nightlyJobOnMySql() {
        jdbc.update("INSERT INTO pending_file_deletions (storage_path, attempts, created_at, last_attempt_at)"
                + " VALUES (?, 1, NOW(6), NOW(6)), (?, 0, NOW(6), NULL)", paths.get(0), paths.get(1));

        fileDeletions.retryPending();

        assertThat(onDisk(paths.get(0))).isFalse();
        assertThat(onDisk(paths.get(1))).isFalse();
        assertThat(pending()).isZero();
    }
}
