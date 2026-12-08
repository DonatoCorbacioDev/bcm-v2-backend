/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.donatodev.bcm_backend.entity.PendingFileDeletion;
import com.donatodev.bcm_backend.repository.PendingFileDeletionRepository;
import com.donatodev.bcm_backend.util.AfterTransaction;

/**
 * Removes stored files whose rows are gone, and never forgets one (Codex
 * review, 08/12: a file whose removal failed stayed on disk, unrecorded).
 * <p>
 * A deleted row's file is recorded in the same transaction that deletes the
 * row, then removed after the commit: a failure, or a stop in between, leaves
 * the record, and the nightly job tries again until the file is gone. A file
 * written for rows that rolled back is removed at once, and recorded only if
 * that fails. Only a stop between writing such a file and its rollback can
 * leave one unrecorded.
 */
@Service
public class StoredFileDeletions {

    private static final Logger logger = LoggerFactory.getLogger(StoredFileDeletions.class);
    /** Files tried a night. */
    static final int BATCH = 500;

    private final PendingFileDeletionRepository repository;
    private final LocalStorageService storage;
    /** After a commit or a rollback the old transaction is over: each write gets its own. */
    private final TransactionTemplate newTransaction;

    public StoredFileDeletions(PendingFileDeletionRepository repository, LocalStorageService storage,
                               PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.storage = storage;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Call in the transaction that deletes the file's row: the file is
     * recorded with it, and removed once that transaction has committed.
     */
    public void deleteAfterCommit(String storagePath) {
        repository.save(PendingFileDeletion.builder().storagePath(storagePath).createdAt(Instant.now()).build());
        AfterTransaction.afterCommit(() -> deleteNow(storagePath));
    }

    /** Call after writing a file for rows that may still roll back. */
    public void deleteOnRollback(String storagePath) {
        AfterTransaction.onRollback(() -> {
            if (!removeFile(storagePath)) {
                inNewTransaction(() -> recordFailure(storagePath));
            }
        });
    }

    /** Every night, after the SEPA retention purge (3:30): the files still recorded. */
    @Scheduled(cron = "0 45 3 * * *")
    public void retryPending() {
        List<PendingFileDeletion> pending = repository.findNextToTry(Limit.of(BATCH));
        int removed = 0;
        for (PendingFileDeletion deletion : pending) {
            if (deleteNow(deletion.getStoragePath())) {
                removed++;
            }
        }
        if (!pending.isEmpty()) {
            logger.info("Pending file deletions: {} removed, {} still on disk", removed, pending.size() - removed);
        }
    }

    /** Removes the file and its record; on failure the record stays, one attempt more. */
    boolean deleteNow(String storagePath) {
        if (removeFile(storagePath)) {
            inNewTransaction(() -> repository.deleteById(storagePath));
            return true;
        }
        inNewTransaction(() -> recordFailure(storagePath));
        return false;
    }

    private boolean removeFile(String storagePath) {
        try {
            storage.deleteDocument(storagePath);
            return true;
        } catch (RuntimeException e) {
            logger.error("A stored file could not be removed, it will be tried again: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    private void recordFailure(String storagePath) {
        PendingFileDeletion deletion = repository.findById(storagePath).orElseGet(() ->
                PendingFileDeletion.builder().storagePath(storagePath).createdAt(Instant.now()).build());
        deletion.setAttempts(deletion.getAttempts() + 1);
        deletion.setLastAttemptAt(Instant.now());
        repository.save(deletion);
    }

    /**
     * Never thrown at the caller: after a commit the user's deletion is saved,
     * after a rollback the request already failed. What isn't written here is
     * still recorded from the main transaction, or is logged.
     */
    private void inNewTransaction(Runnable write) {
        try {
            newTransaction.executeWithoutResult(status -> write.run());
        } catch (RuntimeException e) {
            logger.error("A pending file deletion could not be recorded: {}", e.getClass().getSimpleName());
        }
    }
}
