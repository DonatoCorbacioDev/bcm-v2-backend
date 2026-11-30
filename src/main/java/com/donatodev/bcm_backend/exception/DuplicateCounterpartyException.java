/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.exception;

/**
 * Exception thrown when a counterparty would get the VAT number of another
 * counterparty of the same organization: the VAT number identifies the
 * company, and supplier invoices are matched to it, so two cards with the
 * same one would split its contracts and make the matching ambiguous.
 */
public class DuplicateCounterpartyException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public DuplicateCounterpartyException(String message) {
        super(message);
    }
}
