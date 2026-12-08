/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Month;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.entity.BusinessAreas;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.jwt.JwtUtils;
import com.donatodev.bcm_backend.service.LocalStorageService;
import com.donatodev.bcm_backend.service.StoredFileDeletions;
import com.donatodev.bcm_backend.support.AbstractMySQLIntegrationTest;
import com.donatodev.bcm_backend.support.TestTenant;
import com.donatodev.bcm_backend.support.TestUploads;

import jakarta.persistence.EntityManager;

/**
 * A document uploaded while its contract is being deleted, on MySQL (Codex
 * review 6): both requests take the contract's lock, so whichever comes
 * second waits. Upload first: the deletion lists the new file and removes it.
 * Deletion first: the upload is refused before writing anything. Either way
 * no file is left on disk without a row.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Upload and contract deletion at the same moment leave no file behind (MySQL)")
class ContractDeletionRaceIT extends AbstractMySQLIntegrationTest {

    @TempDir
    static Path uploads;

    @DynamicPropertySource
    static void storeUploadsInATemporaryDirectory(DynamicPropertyRegistry registry) {
        registry.add("storage.upload-dir", () -> uploads.toString());
    }

    @Autowired private MockMvc mvc;
    @Autowired private EntityManager em;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtUtils jwt;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoSpyBean private LocalStorageService storage;
    @MockitoSpyBean private StoredFileDeletions fileDeletions;

    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private UUID orgId;
    private UUID contractId;
    private String adminToken;

    @BeforeEach
    void seed() {
        TenantContext.clear();
        TestTenant.clear();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            Organization org = save(Organization.builder().name("Race").slug(UUID.randomUUID().toString()).build());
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
        });
    }

    @AfterEach
    void clean() {
        pool.shutdownNow();
        TenantContext.clear();
        String org = orgId.toString();
        jdbc.update("DELETE FROM pending_file_deletions WHERE storage_path LIKE ?", "%" + contractId + "%");
        for (String table : List.of("contract_documents", "electronic_invoices", "sepa_payment_batches", "audit_logs")) {
            jdbc.update("DELETE FROM " + table + " WHERE org_id = ?", org);
        }
        jdbc.update("DELETE FROM contract_history WHERE contract_id IN (SELECT id FROM contracts WHERE organization_id = ?)", org);
        for (String table : List.of("contracts", "users", "managers", "counterparties", "business_areas")) {
            jdbc.update("DELETE FROM " + table + " WHERE organization_id = ?", org);
        }
        jdbc.update("DELETE FROM organizations WHERE id = ?", org);
    }

    private <T> T save(T value) {
        em.persist(value);
        return value;
    }

    /** Files on disk under this contract's folders. */
    private long filesOfTheContract() throws IOException {
        try (Stream<Path> all = Files.walk(uploads)) {
            return all.filter(Files::isRegularFile).filter(p -> p.toString().contains(contractId.toString())).count();
        }
    }

    private Future<Integer> upload() {
        MockMultipartFile pdf = new MockMultipartFile("file", "contratto.pdf", "application/pdf", TestUploads.pdf());
        return pool.submit(() -> mvc.perform(multipart("/contracts/" + contractId + "/documents").file(pdf)
                .header("Authorization", "Bearer " + adminToken)).andReturn().getResponse().getStatus());
    }

    private Future<Integer> deleteTheContract() {
        return pool.submit(() -> mvc.perform(delete("/contracts/" + contractId)
                .header("Authorization", "Bearer " + adminToken)).andReturn().getResponse().getStatus());
    }

    private int pending() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM pending_file_deletions WHERE storage_path LIKE ?",
                Integer.class, "%" + contractId + "%");
    }

    @Test
    @DisplayName("Upload first: the deletion waits for it, then lists and removes the new file")
    void uploadFirst() throws Exception {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        doAnswer(call -> {
            writing.countDown();
            go.await(20, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(storage).storeDocument(any(), eq(contractId), any());

        Future<Integer> upload = upload();
        assertThat(writing.await(20, TimeUnit.SECONDS)).isTrue(); // the upload holds the lock
        Future<Integer> deletion = deleteTheContract();
        // Still not finished a full second later: it is waiting for the upload's lock.
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> !deletion.isDone());
        go.countDown();

        assertThat(upload.get(30, TimeUnit.SECONDS)).isEqualTo(201);
        assertThat(deletion.get(30, TimeUnit.SECONDS)).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contract_documents WHERE org_id = ?",
                Integer.class, orgId.toString())).isZero();
        assertThat(filesOfTheContract()).isZero();
        assertThat(pending()).isZero();
    }

    @Test
    @DisplayName("Deletion first: the upload waits, then is refused before writing anything")
    void deletionFirst() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        // Hold the deletion after it has locked the contract and is listing its files.
        doAnswer(call -> {
            locked.countDown();
            go.await(20, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(fileDeletions).deleteAfterCommit(anyString());
        // One file already there, so the deletion has something to list.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            String existing = storage.storeDocument(orgId, contractId, TestUploads.pdf());
            jdbc.update("INSERT INTO contract_documents (id, contract_id, org_id, storage_path, file_name, file_size,"
                    + " content_type, uploaded_at, version_number) VALUES (?, ?, ?, ?, 'a.pdf', 1, 'application/pdf', NOW(6), 1)",
                    UUID.randomUUID().toString(), contractId.toString(), orgId.toString(), existing);
        });

        Future<Integer> deletion = deleteTheContract();
        assertThat(locked.await(20, TimeUnit.SECONDS)).isTrue(); // the deletion holds the lock
        Future<Integer> upload = upload();
        // Still not finished a full second later: it is waiting for the deletion's lock.
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> !upload.isDone());
        go.countDown();

        assertThat(deletion.get(30, TimeUnit.SECONDS)).isEqualTo(204);
        assertThat(upload.get(30, TimeUnit.SECONDS)).isEqualTo(404);
        // Only the file seeded above was ever written: the refused upload wrote nothing.
        verify(storage, times(1)).storeDocument(any(), eq(contractId), any());
        assertThat(filesOfTheContract()).isZero();
        assertThat(pending()).isZero();
    }
}
