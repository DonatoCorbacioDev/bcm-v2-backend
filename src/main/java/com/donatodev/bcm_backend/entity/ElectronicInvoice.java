/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

@Entity
@Table(name = "electronic_invoices")
@Getter
@Setter
@NoArgsConstructor
@SuperBuilder
public class ElectronicInvoice extends StoredFile {

    /**
     * Optimistic locking (V64), as on contracts and counterparties (V61): an
     * update made from a copy read before another one committed, such as a SEPA
     * payment setting the batch, fails instead of writing the old batch back.
     * A primitive on purpose: Spring Data tells a new row by its id, not by a
     * missing version.
     */
    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "supplier_name")
    private String supplierName;

    @Column(name = "supplier_vat_number", length = 30)
    private String supplierVatNumber;

    @Column(name = "document_type", length = 10)
    private String documentType;

    @Column(name = "invoice_number", length = 50)
    private String invoiceNumber;

    @Column(name = "invoice_date")
    private LocalDate invoiceDate;

    @Column(name = "total_amount", precision = 15, scale = 2)
    private BigDecimal totalAmount;

    /** Taxable amount (IVA esclusa): what contract amounts are compared with. */
    @Column(name = "taxable_amount", precision = 15, scale = 2)
    private BigDecimal taxableAmount;

    @Column(name = "vat_amount", precision = 15, scale = 2)
    private BigDecimal vatAmount;

    @Column(name = "currency", length = 3)
    private String currency;

    @OneToMany(mappedBy = "invoice", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("lineNumber ASC")
    @Builder.Default
    private List<InvoiceLineItem> lineItems = new ArrayList<>();

    @Column(name = "supplier_iban", length = 34)
    private String supplierIban;

    @Column(name = "supplier_bic", length = 11)
    private String supplierBic;

    @Column(name = "payment_due_date")
    private LocalDate paymentDueDate;

    /** FatturaPA ModalitaPagamento code (MP05, MP12...), null when not stated: see {@link PaymentMethods}. */
    @Column(name = "payment_method", length = 4)
    private String paymentMethod;

    /**
     * DettaglioPagamento count (V70): more than one means instalments, which
     * a single SEPA transfer of the total would pay early. Null for invoices
     * not read yet (InvoiceInstallmentsBackfill fills them at startup).
     */
    @Column(name = "payment_installments")
    private Integer paymentInstallments;

    /**
     * ImportoPagamento of a single payment (V72): what the supplier asks to be
     * paid, less than the total with a withholding or split payment. Null
     * without payment terms, with instalments, or not read yet.
     */
    @Column(name = "payment_amount", precision = 15, scale = 2)
    private BigDecimal paymentAmount;

    /**
     * What a SEPA transfer pays: the amount the invoice asks for when it
     * states one, otherwise the total (as before V72). Not a getter on
     * purpose: it's derived, not mapped.
     */
    public BigDecimal amountToPay() {
        return paymentAmount != null ? paymentAmount : totalAmount;
    }

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sepa_batch_id")
    private SepaPaymentBatch sepaBatch;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "matched_financial_value_id")
    private FinancialValues matchedFinancialValue;

    @Column(name = "match_confidence")
    private Double matchConfidence;

    @Enumerated(EnumType.STRING)
    @Column(name = "match_status", nullable = false, length = 30)
    @Builder.Default
    private InvoiceMatchStatus matchStatus = InvoiceMatchStatus.UNMATCHED;

    @Column(name = "matched_at")
    private Instant matchedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "matched_by_user_id")
    private Users matchedByUser;

    /** TipoDocumento of a credit note: it reduces what was invoiced. */
    public static final String CREDIT_NOTE = "TD04";

    /**
     * The amount to compare with the contract: the taxable amount (contract
     * amounts are IVA esclusa), or the document total for an invoice parsed
     * before the taxable amount was stored. Not a getter: derived, not mapped.
     */
    public BigDecimal comparableAmount() {
        return taxableAmount != null ? taxableAmount : totalAmount;
    }
}
