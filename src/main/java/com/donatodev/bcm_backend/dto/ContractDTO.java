/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto;

import java.util.UUID;
import java.time.LocalDate;

import com.donatodev.bcm_backend.entity.BillingFrequency;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.WorkflowStage;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;
import com.donatodev.bcm_backend.validation.InputLimits;

/**
 * Data Transfer Object for Contract.
 * <p>
 * Encapsulates all necessary data for contract-related operations in the REST
 * API. Includes nested manager and business area details for complete contract
 * information.
 *
 * @param id the unique identifier of the contract
 * @param counterpartyId the ID of the counterparty (customer/supplier) this contract is with
 * @param counterparty the nested counterparty details (optional)
 * @param contractNumber the contract reference number
 * @param wbsCode the WBS (Work Breakdown Structure) code for project tracking
 * @param projectName the name of the project
 * @param status the current status of the contract (e.g. ACTIVE, EXPIRED)
 * @param startDate the start date of the contract
 * @param endDate the end date of the contract
 * @param areaId the ID of the associated business area
 * @param managerId the ID of the assigned manager
 * @param managerName the name of the assigned manager
 * @param manager the nested manager details (optional)
 * @param area the nested business area details (optional)
 * @param workflowStage the approval workflow stage (null if the contract never entered the workflow)
 * @param financialTypeId the financial type generated {@code FinancialValues} rows should use (optional — see financial terms below)
 * @param annualValue the contract's yearly value in euros, divided across periods per {@code billingFrequency} (optional)
 * @param billingFrequency how often the contract invoices; together with {@code financialTypeId}/{@code annualValue}, opts a contract into automatic financial-value generation (optional)
 * @param autoRenew whether the contract renews tacitly (null = not stated)
 * @param noticeDays days of notice required to stop the tacit renewal (optional)
 * @param noticeMonths the notice in months, when the contract states it in months (optional); wins over noticeDays
 * @param renewalMonths length of each tacit renewal, in months (optional)
 * @param noticeDeadline read-only: last day to give notice, {@code endDate} minus the notice (calendar months or days); null unless both terms are stated
 * @param daysUntilNoticeDeadline read-only: days left until {@code noticeDeadline}, for ACTIVE contracts
 */
public record ContractDTO(
        UUID id,
        @NotNull(message = "Controparte obbligatoria") UUID counterpartyId,
        CounterpartyDTO counterparty,
        @NotBlank(message = "Numero contratto obbligatorio")
        @Size(max = 255, message = "Il numero contratto non può superare 255 caratteri") String contractNumber,
        @Size(max = 50, message = "Il codice WBS non può superare 50 caratteri") String wbsCode,
        @Size(max = 100, message = "Il nome progetto non può superare 100 caratteri") String projectName,
        ContractStatus status,
        @NotNull(message = "Data inizio obbligatoria") LocalDate startDate,
        @NotNull(message = "Data fine obbligatoria") LocalDate endDate,
        @NotNull(message = "Area aziendale obbligatoria") UUID areaId,
        UUID managerId,
        String managerName,
        ManagerDTO manager,
        BusinessAreaDTO area,
        Integer daysUntilExpiry,
        WorkflowStage workflowStage,
        UUID financialTypeId,
        @DecimalMin(value = "0", message = "Il valore annuo non può essere negativo")
        @DecimalMax(value = InputLimits.MAX_AMOUNT, message = "Importo troppo grande") Double annualValue,
        BillingFrequency billingFrequency,
        Boolean autoRenew,
        @Min(value = 0, message = "Il preavviso non può essere negativo")
        @Max(value = 3650, message = "Il preavviso non può superare i 10 anni") Integer noticeDays,
        @Min(value = 1, message = "La durata del rinnovo deve essere di almeno 1 mese")
        @Max(value = 120, message = "La durata del rinnovo non può superare i 120 mesi") Integer renewalMonths,
        LocalDate noticeDeadline,
        Integer daysUntilNoticeDeadline,
        // The row's version when read (V61): sent back on an update, which is
        // refused (409) if someone changed the contract meanwhile. Null: not checked.
        Long version,
        // The notice in calendar months ("3 mesi"), counted as the contract
        // says it: 3 months before 31 October is 31 July, not 90 days (2 August).
        @Min(value = 1, message = "Il preavviso in mesi deve essere di almeno 1 mese")
        @Max(value = 120, message = "Il preavviso non può superare i 120 mesi") Integer noticeMonths
        ) {

    /** Without the notice in months: call sites predating it. */
    public ContractDTO(UUID id, UUID counterpartyId, CounterpartyDTO counterparty, String contractNumber, String wbsCode,
            String projectName, ContractStatus status, LocalDate startDate, LocalDate endDate,
            UUID areaId, UUID managerId, String managerName, ManagerDTO manager, BusinessAreaDTO area,
            Integer daysUntilExpiry, WorkflowStage workflowStage, UUID financialTypeId, Double annualValue,
            BillingFrequency billingFrequency, Boolean autoRenew, Integer noticeDays, Integer renewalMonths,
            LocalDate noticeDeadline, Integer daysUntilNoticeDeadline, Long version) {
        this(id, counterpartyId, counterparty, contractNumber, wbsCode, projectName, status, startDate, endDate,
                areaId, managerId, managerName, manager, area, daysUntilExpiry, workflowStage, financialTypeId,
                annualValue, billingFrequency, autoRenew, noticeDays, renewalMonths, noticeDeadline,
                daysUntilNoticeDeadline, version, null);
    }

    /** Without the version: call sites predating optimistic locking. */
    public ContractDTO(UUID id, UUID counterpartyId, CounterpartyDTO counterparty, String contractNumber, String wbsCode,
            String projectName, ContractStatus status, LocalDate startDate, LocalDate endDate,
            UUID areaId, UUID managerId, String managerName, ManagerDTO manager, BusinessAreaDTO area,
            Integer daysUntilExpiry, WorkflowStage workflowStage, UUID financialTypeId, Double annualValue,
            BillingFrequency billingFrequency, Boolean autoRenew, Integer noticeDays, Integer renewalMonths,
            LocalDate noticeDeadline, Integer daysUntilNoticeDeadline) {
        this(id, counterpartyId, counterparty, contractNumber, wbsCode, projectName, status, startDate, endDate,
                areaId, managerId, managerName, manager, area, daysUntilExpiry, workflowStage, financialTypeId,
                annualValue, billingFrequency, autoRenew, noticeDays, renewalMonths, noticeDeadline,
                daysUntilNoticeDeadline, null);
    }

    /**
     * Compatibility constructor for call sites predating tacit renewal terms —
     * defaults them to {@code null} ("not stated").
     */
    public ContractDTO(UUID id, UUID counterpartyId, CounterpartyDTO counterparty, String contractNumber, String wbsCode,
            String projectName, ContractStatus status, LocalDate startDate, LocalDate endDate,
            UUID areaId, UUID managerId, String managerName, ManagerDTO manager, BusinessAreaDTO area,
            Integer daysUntilExpiry, WorkflowStage workflowStage, UUID financialTypeId, Double annualValue,
            BillingFrequency billingFrequency) {
        this(id, counterpartyId, counterparty, contractNumber, wbsCode, projectName, status, startDate, endDate,
                areaId, managerId, managerName, manager, area, daysUntilExpiry, workflowStage, financialTypeId,
                annualValue, billingFrequency, null, null, null, null, null);
    }

    /**
     * Compatibility constructor for call sites predating optional financial
     * terms on a contract — defaults {@code financialTypeId}/{@code annualValue}/
     * {@code billingFrequency} to {@code null} (contract not auto-generating
     * its financial values).
     */
    public ContractDTO(UUID id, UUID counterpartyId, CounterpartyDTO counterparty, String contractNumber, String wbsCode,
            String projectName, ContractStatus status, LocalDate startDate, LocalDate endDate,
            UUID areaId, UUID managerId, String managerName, ManagerDTO manager, BusinessAreaDTO area,
            Integer daysUntilExpiry, WorkflowStage workflowStage) {
        this(id, counterpartyId, counterparty, contractNumber, wbsCode, projectName, status, startDate, endDate,
                areaId, managerId, managerName, manager, area, daysUntilExpiry, workflowStage, null, null, null);
    }

    /**
     * Compatibility constructor for call sites predating the approval
     * workflow — defaults {@code workflowStage} (and the financial-terms
     * fields) to {@code null}.
     */
    public ContractDTO(UUID id, UUID counterpartyId, CounterpartyDTO counterparty, String contractNumber, String wbsCode,
            String projectName, ContractStatus status, LocalDate startDate, LocalDate endDate,
            UUID areaId, UUID managerId, String managerName, ManagerDTO manager, BusinessAreaDTO area,
            Integer daysUntilExpiry) {
        this(id, counterpartyId, counterparty, contractNumber, wbsCode, projectName, status, startDate, endDate,
                areaId, managerId, managerName, manager, area, daysUntilExpiry, null);
    }
}
