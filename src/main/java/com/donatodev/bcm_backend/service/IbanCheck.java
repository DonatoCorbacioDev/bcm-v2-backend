/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.InvoiceIbanRow;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.entity.PaymentMethods;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;

/**
 * The one check behind "verify the IBAN before paying", shared by the Home,
 * the invoice list and the SEPA payment so the three never disagree.
 * <p>
 * An invoice paid by transfer needs checking when it asks for an IBAN other
 * than its supplier's verified one, or, while the supplier has none verified,
 * when the supplier's invoices ask for more than one IBAN: one of them may be
 * a fraudster's, and the first payment would otherwise make it the trusted one
 * (docs/BUSINESS_RULES.md, IBAN).
 */
@Component
public class IbanCheck {

    private final ElectronicInvoiceRepository invoiceRepository;

    public IbanCheck(ElectronicInvoiceRepository invoiceRepository) {
        this.invoiceRepository = invoiceRepository;
    }

    /** The organization's suppliers with no verified IBAN whose invoices ask for more than one. */
    public Set<UUID> suppliersWithDifferentIbans(UUID orgId) {
        Map<UUID, Set<String>> ibans = new HashMap<>();
        for (InvoiceIbanRow row : invoiceRepository.findIbansOfUnverifiedSuppliers(orgId)) {
            if (PaymentMethods.paidByTransfer(row.paymentMethod())) {
                ibans.computeIfAbsent(row.counterpartyId(), id -> new HashSet<>()).add(normalize(row.supplierIban()));
            }
        }
        Set<UUID> conflicting = new HashSet<>();
        ibans.forEach((id, distinct) -> {
            if (distinct.size() > 1) {
                conflicting.add(id);
            }
        });
        return conflicting;
    }

    /** True when this supplier, of the current organization, has no verified IBAN and its invoices ask for more than one. */
    public boolean hasDifferentIbans(Counterparty supplier) {
        if (supplier == null || supplier.getVerifiedIban() != null) {
            return false;
        }
        List<InvoiceIbanRow> rows = invoiceRepository.findIbansOfSupplier(TenantContext.require(), supplier.getId());
        return rows.stream()
                .filter(row -> PaymentMethods.paidByTransfer(row.paymentMethod()))
                .map(row -> normalize(row.supplierIban()))
                .distinct()
                .count() > 1;
    }

    /**
     * Whether this invoice must not be paid before someone checks its IBAN.
     *
     * @param differentIbans the supplier's invoices ask for more than one IBAN
     *                       (see {@link #hasDifferentIbans}); only read while
     *                       the supplier has none verified
     */
    public static boolean needsCheck(ElectronicInvoice invoice, Counterparty supplier, boolean differentIbans) {
        if (invoice.getSupplierIban() == null || supplier == null) {
            return false;
        }
        // The IBAN only matters to an invoice BCM pays by transfer: with RiBa
        // or a direct debit no money is sent to it.
        if (!PaymentMethods.paidByTransfer(invoice.getPaymentMethod())) {
            return false;
        }
        if (supplier.getVerifiedIban() == null) {
            return differentIbans;
        }
        return !normalize(supplier.getVerifiedIban()).equals(normalize(invoice.getSupplierIban()));
    }

    /**
     * Both sides normalized the same way, then compared exactly: an IBAN is
     * ASCII letters and digits, so equalsIgnoreCase's Unicode case folding
     * (what IMPROPER_UNICODE warns about) has no business here.
     */
    static String normalize(String iban) {
        return iban.replace(" ", "").toUpperCase(Locale.ROOT);
    }
}
