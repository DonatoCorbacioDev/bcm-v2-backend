/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.repository;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.donatodev.bcm_backend.entity.PendingFileDeletion;

public interface PendingFileDeletionRepository extends JpaRepository<PendingFileDeletion, String> {

    /**
     * A night's batch: never tried first, then the longest since their last
     * try. Each failure moves a file to the back, so files that keep failing
     * can't hold up the others (Codex review 6).
     */
    @Query("SELECT p FROM PendingFileDeletion p ORDER BY p.lastAttemptAt ASC NULLS FIRST, p.createdAt ASC")
    List<PendingFileDeletion> findNextToTry(Limit limit);
}
