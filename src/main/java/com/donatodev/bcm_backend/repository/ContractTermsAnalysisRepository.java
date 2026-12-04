/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.donatodev.bcm_backend.entity.ContractTermsAnalysis;
import com.donatodev.bcm_backend.entity.ContractTermsAnalysis.Status;

public interface ContractTermsAnalysisRepository extends JpaRepository<ContractTermsAnalysis, UUID> {

    /** The reading of this exact text of this document, in this organization. */
    Optional<ContractTermsAnalysis> findByOrgIdAndDocumentIdAndTextSha256(UUID orgId, UUID documentId, String textSha256);

    /** Every reading of this organization, oldest first: for its export. */
    List<ContractTermsAnalysis> findAllByOrgIdOrderByRequestedAtAsc(UUID orgId);

    /** How many readings of this organization are in these states (waiting or running). */
    long countByOrgIdAndStatusIn(UUID orgId, java.util.Collection<Status> statuses);

    /** The oldest waiting reading: the queue runs one at a time, first come first served. */
    Optional<ContractTermsAnalysis> findFirstByStatusOrderByRequestedAtAsc(Status status);

    /**
     * Takes a waiting reading for this worker. 0 rows means another worker took
     * it first: the status check makes the claim atomic on any database.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ContractTermsAnalysis a SET a.status = com.donatodev.bcm_backend.entity.ContractTermsAnalysis.Status.RUNNING, "
            + "a.startedAt = :now, a.version = a.version + 1 "
            + "WHERE a.id = :id AND a.status = com.donatodev.bcm_backend.entity.ContractTermsAnalysis.Status.PENDING")
    int claim(@Param("id") UUID id, @Param("now") Instant now);

    /** Readings left running by a crash or a hung call: older than the cut-off, they are given up. */
    List<ContractTermsAnalysis> findByStatusAndStartedAtBefore(Status status, Instant cutoff);
}
