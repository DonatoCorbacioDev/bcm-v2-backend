/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.repository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.donatodev.bcm_backend.entity.ContractReminder;
import com.donatodev.bcm_backend.entity.ContractReminder.Kind;

public interface ContractReminderRepository extends JpaRepository<ContractReminder, UUID> {

    /** This reminder of this contract, in this organization. */
    Optional<ContractReminder> findByOrgIdAndContractIdAndKindAndTargetDateAndThresholdDays(
            UUID orgId, UUID contractId, Kind kind, LocalDate targetDate, int thresholdDays);
}
