/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto;

import java.util.UUID;

/**
 * The IBAN an invoice asks to be paid on, with its supplier and payment method:
 * what the IBAN check needs, without loading whole invoices.
 */
public record InvoiceIbanRow(UUID counterpartyId, String supplierIban, String paymentMethod) {
}
