/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.donatodev.bcm_backend.dto.FatturaPaInvoiceData;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;

/**
 * Counts the instalments of invoices uploaded before V70 from their stored
 * XML, so an old invoice paid in instalments isn't offered for one SEPA
 * transfer of its total. An invoice with no payment terms gets 0 (not null):
 * it has been looked at, and isn't parsed again on every start. Same approach
 * as {@link InvoicePaymentMethodBackfill}.
 * <p>
 * Since V72 it also reads the amount to pay (ImportoPagamento) of
 * single-payment invoices, so an old invoice with a withholding isn't paid
 * in full by the SEPA file.
 */
@Service
public class InvoiceInstallmentsBackfill {

    private static final Logger logger = LoggerFactory.getLogger(InvoiceInstallmentsBackfill.class);

    private final ElectronicInvoiceRepository invoiceRepository;
    private final LocalStorageService localStorageService;
    private final FatturaPaXmlParserService parser;

    public InvoiceInstallmentsBackfill(ElectronicInvoiceRepository invoiceRepository,
                                        LocalStorageService localStorageService,
                                        FatturaPaXmlParserService parser) {
        this.invoiceRepository = invoiceRepository;
        this.localStorageService = localStorageService;
        this.parser = parser;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void backfill() {
        int filled = 0;
        int skipped = 0;
        for (ElectronicInvoice invoice
                : invoiceRepository.findByPaymentInstallmentsIsNullOrPaymentInstallmentsAndPaymentAmountIsNull(1)) {
            try {
                FatturaPaInvoiceData parsed = parser.parse(localStorageService.readDocument(invoice.getStoragePath()));
                invoice.setPaymentInstallments(parsed.paymentInstallments());
                invoice.setPaymentAmount(parsed.paymentAmount());
                invoiceRepository.save(invoice);
                filled++;
            } catch (RuntimeException e) {
                // File gone or unreadable: left null, tried again next start.
                skipped++;
                logger.warn("Could not read the payment terms of invoice {}: {}", invoice.getId(), e.getClass().getSimpleName());
            }
        }
        if (filled > 0 || skipped > 0) {
            logger.info("Invoice payment terms backfill: {} filled, {} skipped", filled, skipped);
        }
    }
}
