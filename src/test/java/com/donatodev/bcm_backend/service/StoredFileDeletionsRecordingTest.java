/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import com.donatodev.bcm_backend.repository.PendingFileDeletionRepository;

@ExtendWith(MockitoExtension.class)
@DisplayName("StoredFileDeletions: the database failing after the commit")
class StoredFileDeletionsRecordingTest {

    @Mock private PendingFileDeletionRepository repository;
    @Mock private LocalStorageService storage;
    @Mock private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("The file is removed but its record can't be cleared: logged, never thrown at the user's request")
    void recordNotClearedIsNotThrown() {
        StoredFileDeletions deletions = new StoredFileDeletions(repository, storage, transactionManager);
        doThrow(new IllegalStateException("database gone")).when(repository).deleteById("contracts/a/b/c.pdf");

        assertDoesNotThrow(() -> deletions.deleteNow("contracts/a/b/c.pdf"));

        verify(storage).deleteDocument("contracts/a/b/c.pdf");
    }
}
