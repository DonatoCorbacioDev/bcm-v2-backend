/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One line of a batch upload's report: the file, what became of it and why,
 * and, when stored, its contract.
 *
 * @param fileName the file, as in the batch (no folders)
 * @param status what became of it
 * @param message why, in the user's words; null when it simply went in
 * @param supplierName the supplier, when the invoice could be read
 * @param supplierVatNumber its VAT number, when read
 * @param invoiceNumber the invoice number, when read
 * @param invoiceDate the invoice date, when read
 * @param taxableAmount the amount compared with the contract (IVA esclusa), when read
 * @param contractId the contract it went into, when stored
 * @param contractNumber that contract's number, when stored
 * @param counterpartyId the supplier's counterparty, to fix a NO_CONTRACT or AMBIGUOUS one
 * @param ibanChanged true when it asks to be paid on another IBAN than the verified one
 */
public record InvoiceBatchItemDTO(
        String fileName,
        InvoiceBatchStatus status,
        String message,
        String supplierName,
        String supplierVatNumber,
        String invoiceNumber,
        LocalDate invoiceDate,
        BigDecimal taxableAmount,
        UUID contractId,
        String contractNumber,
        UUID counterpartyId,
        boolean ibanChanged) {}
