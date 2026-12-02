/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@DisplayName("AfterTransaction: work tied to the outcome of the current transaction")
class AfterTransactionTest {

    private final AtomicInteger runs = new AtomicInteger();

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static void complete(int status) {
        for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations()) {
            if (status == TransactionSynchronization.STATUS_COMMITTED) {
                s.afterCommit();
            }
            s.afterCompletion(status);
        }
    }

    @Test
    @DisplayName("outside a transaction: afterCommit runs at once, onRollback never")
    void outsideATransaction() {
        AfterTransaction.afterCommit(runs::incrementAndGet);
        AfterTransaction.onRollback(runs::incrementAndGet);

        assertThat(runs).hasValue(1);
    }

    @Test
    @DisplayName("a commit runs the afterCommit work only")
    void onCommit() {
        TransactionSynchronizationManager.initSynchronization();
        AfterTransaction.afterCommit(runs::incrementAndGet);
        AfterTransaction.onRollback(() -> runs.addAndGet(100));

        complete(TransactionSynchronization.STATUS_COMMITTED);

        assertThat(runs).hasValue(1);
    }

    @Test
    @DisplayName("a rollback runs the onRollback work only, e.g. removing a file written for rows that will not exist")
    void onRollback() {
        TransactionSynchronizationManager.initSynchronization();
        AfterTransaction.afterCommit(() -> runs.addAndGet(100));
        AfterTransaction.onRollback(runs::incrementAndGet);

        complete(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertThat(runs).hasValue(1);
    }
}
