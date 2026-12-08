/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.donatodev.bcm_backend.entity.PendingFileDeletion;
import com.donatodev.bcm_backend.repository.PendingFileDeletionRepository;

/**
 * With real transactions and real files (target/test-uploads): a stored file
 * whose row is gone is removed, or stays recorded until the nightly job
 * removes it. The disk failing is simulated on the storage (spy).
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("StoredFileDeletions: a deleted row's file is removed, now or on a later night")
class StoredFileDeletionsTest {

    @Autowired private StoredFileDeletions deletions;
    @Autowired private PendingFileDeletionRepository pending;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoSpyBean private LocalStorageService storage;

    private TransactionTemplate transaction;
    private String path;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        path = storage.storeDocument(UUID.randomUUID(), UUID.randomUUID(), "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8));
        pending.deleteAll();
    }

    @AfterEach
    void cleanUp() {
        reset(storage); // a simulated disk failure must not outlive its test
        pending.deleteAll();
        if (onDisk()) {
            storage.deleteDocument(path);
        }
    }

    private boolean onDisk() {
        try {
            storage.readDocument(path);
            return true;
        } catch (UncheckedIOException e) {
            return false;
        }
    }

    private void diskFailsOnce() {
        doThrow(new UncheckedIOException("disk", new IOException("disk"))).doCallRealMethod()
                .when(storage).deleteDocument(path);
    }

    @Test
    @DisplayName("Removed once the row's deletion commits, and nothing stays recorded")
    void removedAfterCommit() {
        transaction.executeWithoutResult(status -> deletions.deleteAfterCommit(path));

        assertThat(onDisk()).isFalse();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("The disk fails: the file stays recorded, and the nightly job removes it")
    void failedRemovalIsRetried() {
        diskFailsOnce();

        transaction.executeWithoutResult(status -> deletions.deleteAfterCommit(path));

        assertThat(onDisk()).isTrue();
        assertThat(pending.findById(path)).get().extracting(PendingFileDeletion::getAttempts).isEqualTo(1);

        deletions.retryPending();

        assertThat(onDisk()).isFalse();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("A stop between the commit and the removal: the record committed with the row is enough")
    void stopAfterCommitIsRecovered() {
        // What the commit leaves when the server stops before removing the file.
        pending.save(PendingFileDeletion.builder().storagePath(path).createdAt(Instant.now()).build());

        deletions.retryPending();

        assertThat(onDisk()).isFalse();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("The row's deletion rolls back: the file is kept, and nothing is recorded")
    void rolledBackDeletionKeepsTheFile() {
        transaction.executeWithoutResult(status -> {
            deletions.deleteAfterCommit(path);
            status.setRollbackOnly();
        });

        assertThat(onDisk()).isTrue();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("A file written for rows that rolled back: removed; if that fails, recorded and retried")
    void fileOfRolledBackRows() {
        diskFailsOnce();

        transaction.executeWithoutResult(status -> {
            deletions.deleteOnRollback(path);
            status.setRollbackOnly();
        });

        assertThat(onDisk()).isTrue();
        assertThat(pending.findById(path)).get().extracting(PendingFileDeletion::getAttempts).isEqualTo(1);

        deletions.retryPending();

        assertThat(onDisk()).isFalse();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("A file written for rows that rolled back is removed at once, and nothing is recorded")
    void fileOfRolledBackRowsRemoved() {
        transaction.executeWithoutResult(status -> {
            deletions.deleteOnRollback(path);
            status.setRollbackOnly();
        });

        assertThat(onDisk()).isFalse();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("Still failing at night: the record stays, one attempt more; nothing pending, nothing done")
    void stillFailingAtNight() {
        doThrow(new UncheckedIOException("disk", new IOException("disk"))).when(storage).deleteDocument(path);
        pending.save(PendingFileDeletion.builder().storagePath(path).createdAt(Instant.now()).build());

        deletions.retryPending();
        deletions.retryPending();

        assertThat(onDisk()).isTrue();
        assertThat(pending.findById(path)).get().extracting(PendingFileDeletion::getAttempts).isEqualTo(2);

        pending.deleteAll();
        deletions.retryPending();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("A full batch of files that keep failing doesn't hold up a newer one that can go")
    void stuckFilesDontStarveTheRest() {
        Instant longAgo = Instant.now().minusSeconds(86_400);
        List<PendingFileDeletion> stuck = IntStream.range(0, StoredFileDeletions.BATCH)
                .mapToObj(i -> PendingFileDeletion.builder().storagePath("contracts/stuck/" + i + ".pdf")
                        .createdAt(longAgo).lastAttemptAt(longAgo).attempts(1).build())
                .toList();
        pending.saveAll(stuck);
        doThrow(new UncheckedIOException("disk", new IOException("disk")))
                .when(storage).deleteDocument(argThat(p -> p.startsWith("contracts/stuck/")));
        pending.save(PendingFileDeletion.builder().storagePath(path).createdAt(Instant.now()).build());

        deletions.retryPending();

        assertThat(onDisk()).isFalse();
        assertThat(pending.existsById(path)).isFalse();
        assertThat(pending.count()).isEqualTo(StoredFileDeletions.BATCH);
    }

    @Test
    @DisplayName("Rows that commit keep the file they were written for")
    void committedRowsKeepTheirFile() {
        transaction.executeWithoutResult(status -> deletions.deleteOnRollback(path));

        assertThat(onDisk()).isTrue();
        assertThat(pending.count()).isZero();
    }

    @Test
    @DisplayName("A file already gone counts as removed: its record goes")
    void alreadyGone() {
        storage.deleteDocument(path);
        pending.save(PendingFileDeletion.builder().storagePath(path).createdAt(Instant.now()).build());

        deletions.retryPending();

        assertThat(pending.count()).isZero();
    }
}
