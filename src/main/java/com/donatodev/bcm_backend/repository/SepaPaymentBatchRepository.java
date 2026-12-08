/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.repository;

import java.util.UUID;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.donatodev.bcm_backend.entity.SepaPaymentBatch;

@Repository
public interface SepaPaymentBatchRepository extends JpaRepository<SepaPaymentBatch, UUID> {

    List<SepaPaymentBatch> findByContractIdOrderByCreatedAtDesc(UUID contractId);

    Optional<SepaPaymentBatch> findByIdAndContractId(UUID id, UUID contractId);

    /** Its files' paths, to remove them from disk when the contract is deleted (ContractService). */
    @Query("SELECT b.storagePath FROM SepaPaymentBatch b WHERE b.contract.id = :contractId AND b.contract.organization.id = :orgId")
    List<String> findStoragePathsByOrgIdAndContractId(@Param("orgId") UUID orgId, @Param("contractId") UUID contractId);

    /**
     * Batches older than the retention cutoff, backing
     * {@code SepaPaymentRetentionService}. Returned as entities (not a bulk
     * delete) because each one's file on disk must be removed too.
     */
    List<SepaPaymentBatch> findByCreatedAtBefore(Instant cutoff);

    // Scoped through the contract rather than the row's own org_id column,
    // which older rows may lack: the contract is always set and always knows its org.
    List<SepaPaymentBatch> findAllByContract_Organization_Id(UUID organizationId);
}
