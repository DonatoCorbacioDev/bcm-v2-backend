/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.Month;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.donatodev.bcm_backend.entity.Contracts;

/** The batch's two pure rules: which contract is in force on a date, and which error text a user may read. */
class InvoiceBatchHelpersTest {

    private static final LocalDate MARCH_15 = LocalDate.of(2026, Month.MARCH, 15);

    private static Contracts contract(LocalDate start, LocalDate end) {
        return Contracts.builder().startDate(start).endDate(end).build();
    }

    @Test
    @DisplayName("a contract is in force from its start to its end, either of which may be open")
    void inForce() {
        Contracts year = contract(LocalDate.of(2026, Month.JANUARY, 1), LocalDate.of(2026, Month.DECEMBER, 31));
        assertThat(InvoiceBatchService.covers(year, MARCH_15)).isTrue();
        assertThat(InvoiceBatchService.covers(year, LocalDate.of(2025, Month.DECEMBER, 31))).isFalse();
        assertThat(InvoiceBatchService.covers(year, LocalDate.of(2027, Month.JANUARY, 1))).isFalse();
        assertThat(InvoiceBatchService.covers(year, null)).isFalse();
        assertThat(InvoiceBatchService.covers(contract(null, null), MARCH_15)).isTrue();
    }

    @Test
    @DisplayName("an error's own message is shown only when it is a short sentence for the user")
    void readableMessages() {
        assertThat(InvoiceBatchService.readable(new IllegalStateException("Fattura duplicata"), "x")).isEqualTo("Fattura duplicata");
        assertThat(InvoiceBatchService.readable(new IllegalStateException(), "x")).isEqualTo("x");
        assertThat(InvoiceBatchService.readable(new IllegalStateException("  "), "x")).isEqualTo("x");
        assertThat(InvoiceBatchService.readable(new IllegalStateException("a".repeat(201)), "x")).isEqualTo("x");
        assertThat(InvoiceBatchService.readable(new IllegalStateException("java.io.IOException: boom"), "x")).isEqualTo("x");
    }
}
