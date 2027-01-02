/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.entity;

import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import jakarta.persistence.*;
import lombok.*;

/**
 * Represents a company contract entity stored in the "contracts" table.
 * This entity holds all relevant information regarding a contract such as
 * counterparty, project, associated business area, manager, and contract status.
 * <p>
 * Each contract can optionally be linked to a manager and must belong to a business area.
 * The contract status is represented as an enum and stored as a string in the database.
 * </p>
 */
@NamedEntityGraph(
    name = "contracts.withManagerAndArea",
    attributeNodes = {
        @NamedAttributeNode("manager"),
        @NamedAttributeNode("businessArea"),
        @NamedAttributeNode("counterparty")
    }
)
@Entity
@Table(name = "contracts", uniqueConstraints = @UniqueConstraint(
        name = "uq_ctr_num_org", columnNames = {"contract_number", "organization_id"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Contracts {

    /**
     * Primary key - Unique identifier for each contract.
     * Auto-generated using the database's identity strategy.
     */
    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    /**
     * Optimistic locking (V61): checked and incremented on every update, so
     * of two overlapping changes the second fails instead of overwriting the
     * first. A primitive on purpose: Spring Data then tells a new row from an
     * existing one by its id, as before, not by a missing version.
     */
    @Version
    @Column(nullable = false)
    private long version;

    /**
     * The company this contract is with — a customer, a supplier, or both.
     * Cannot be null.
     */
    @ManyToOne
    @JoinColumn(name = "counterparty_id", nullable = false)
    private Counterparty counterparty;

    /**
     * Unique identifier number for the contract.
     * Must be unique within its organization and not null.
     */
    @Column(name = "contract_number", nullable = false)
    private String contractNumber;

    /**
     * Optional WBS (Work Breakdown Structure) code for project tracking.
     */
    @Column(name = "wbs_code")
    private String wbsCode;

    /**
     * Optional project name associated with the contract.
     */
    @Column(name = "project_name")
    private String projectName;

    /**
     * Reference to the business area to which this contract belongs.
     * Cannot be null.
     */
    @ManyToOne
    @JoinColumn(name = "area_id", nullable = false)
    private BusinessAreas businessArea;

    /**
     * Optional reference to the manager assigned to this contract.
     * This field can be null if no manager is assigned.
     */
    @ManyToOne
    @JoinColumn(name = "manager_id")
    private Managers manager;

    /**
     * Start date of the contract.
     * This field is mandatory.
     */
    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    /**
     * Optional end date of the contract.
     * Can be null for ongoing contracts.
     */
    @Column(name = "end_date")
    private LocalDate endDate;

    /**
     * Status of the contract (e.g., ACTIVE, CANCELLED, EXPIRED).
     * Stored as a string in the database.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ContractStatus status;

    /**
     * Timestamp when the contract was created.
     * Automatically set at creation and cannot be updated later.
     */
    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now(ZoneId.systemDefault());

    @ManyToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "organization_id")
    private Organization organization;

    /**
     * Approval workflow stage. Only meaningful while {@link #status} is
     * {@link ContractStatus#DRAFT}; {@code null} for contracts created
     * directly as ACTIVE/EXPIRED/CANCELLED, which never enter the workflow.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "workflow_stage")
    private WorkflowStage workflowStage;

    /**
     * Optional financial terms — when {@link #financialType}, {@link #annualValue}
     * and {@link #billingFrequency} are all set, {@code ContractFinancialGenerationService}
     * auto-generates the contract's {@link FinancialValues} rows instead of
     * requiring them to be entered one at a time. A contract with none of
     * these set behaves exactly as before (fully manual entry).
     */
    @ManyToOne
    @JoinColumn(name = "financial_type_id")
    private FinancialTypes financialType;

    /** The contract's yearly value in euros; divided by {@link BillingFrequency#getPeriodsPerYear()} for each generated row. */
    @Column(name = "annual_value")
    private Double annualValue;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_frequency")
    private BillingFrequency billingFrequency;

    /**
     * Tacit renewal terms, all optional and stated by the user (never
     * inferred): {@code null} means "not stated", and such a contract behaves
     * as before. With {@code autoRenew} the date that matters is
     * {@link #noticeDeadline()}, not the end date.
     */
    @Column(name = "auto_renew")
    private Boolean autoRenew;

    /** Days of notice the contract requires to stop a tacit renewal. */
    @Column(name = "notice_days")
    private Integer noticeDays;

    /**
     * The notice in calendar months, when the contract states it so (V71);
     * null otherwise. Set instead of {@link #noticeDays}, never with it.
     */
    @Column(name = "notice_months")
    private Integer noticeMonths;

    /** Length of each tacit renewal, in months. */
    @Column(name = "renewal_months")
    private Integer renewalMonths;

    /**
     * The notice as the contract states it, "3 mesi", "1 mese" or "90 giorni",
     * for the texts BCM writes (the reminder email); null when not stated.
     * Not a getter on purpose: it's derived, not mapped.
     */
    public String noticeAsWritten() {
        if (noticeMonths != null) {
            return noticeMonths + (noticeMonths == 1 ? " mese" : " mesi");
        }
        if (noticeDays != null) {
            return noticeDays + (noticeDays == 1 ? " giorno" : " giorni");
        }
        return null;
    }

    /**
     * The last day to give notice, or {@code null} when the contract doesn't
     * renew tacitly or its notice period isn't stated. A notice in months is
     * counted in calendar months, as the contract states it and as the public
     * calculator counts it (lib/noticeDeadline.ts): 3 months before 31 October
     * is 31 July, and before 31 May it is the last day of February. A notice
     * in days is {@code endDate - noticeDays}. Not a getter on purpose: it's
     * derived, not mapped.
     */
    public LocalDate noticeDeadline() {
        if (!Boolean.TRUE.equals(autoRenew) || endDate == null) {
            return null;
        }
        if (noticeMonths != null) {
            return endDate.minusMonths(noticeMonths);
        }
        return noticeDays == null ? null : endDate.minusDays(noticeDays);
    }

    /** True when the contract renews tacitly and states for how long, so it can be renewed. */
    public boolean renewsTacitly() {
        return Boolean.TRUE.equals(autoRenew) && renewalMonths != null;
    }
}
