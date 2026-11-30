/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto;

/** What became of one invoice of a batch upload. */
public enum InvoiceBatchStatus {
    /** Stored in the one contract it belongs to. */
    ASSIGNED,
    /** Already on file (same supplier, number and type): skipped. */
    DUPLICATE,
    /** No contract with its supplier, or none the caller may reach. */
    NO_CONTRACT,
    /** Several contracts with its supplier and nothing to tell them apart: the user chooses. */
    AMBIGUOUS,
    /** Not a FatturaPA invoice BCM can read. */
    UNREADABLE,
    /** Refused: the antivirus, the storage quota, or another rule. */
    REFUSED
}
