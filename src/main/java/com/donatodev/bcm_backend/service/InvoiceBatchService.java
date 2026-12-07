/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.ElectronicInvoiceDTO;
import com.donatodev.bcm_backend.dto.FatturaPaInvoiceData;
import com.donatodev.bcm_backend.dto.InvoiceBatchItemDTO;
import com.donatodev.bcm_backend.dto.InvoiceBatchStatus;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.exception.DuplicateInvoiceException;
import com.donatodev.bcm_backend.exception.TierLimitExceededException;
import com.donatodev.bcm_backend.exception.UnsafeFileException;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.repository.FinancialValuesRepository;
import com.donatodev.bcm_backend.upload.UploadChecks;
import com.donatodev.bcm_backend.upload.UploadChecks.BatchFile;

/**
 * Many supplier invoices at once (the month's ZIP from the Cassetto fiscale,
 * or a handful of .xml / .p7m files), each put in the contract it belongs to:
 * the supplier's VAT number finds the counterparty, the invoice date the
 * contract in force, the month's expected amount settles between several.
 * BCM never guesses: an invoice it cannot place is reported, with the reason,
 * for the user to load by hand. Each invoice is stored on its own (its own
 * transaction): a broken one never stops the others.
 */
@Service
public class InvoiceBatchService {

    /** A month's expected amount and the invoice's taxable amount agree within 1%. */
    private static final double AMOUNT_TOLERANCE = 0.01;

    private final UploadChecks uploadChecks;
    private final FatturaPaXmlParserService parser;
    private final ElectronicInvoiceService invoiceService;
    private final CounterpartiesRepository counterpartiesRepository;
    private final ContractsRepository contractsRepository;
    private final FinancialValuesRepository financialValuesRepository;
    private final ContractAccessGuard contractAccessGuard;
    private final ElectronicInvoiceRepository invoiceRepository;

    public InvoiceBatchService(UploadChecks uploadChecks, FatturaPaXmlParserService parser,
            ElectronicInvoiceService invoiceService, CounterpartiesRepository counterpartiesRepository,
            ContractsRepository contractsRepository, FinancialValuesRepository financialValuesRepository,
            ContractAccessGuard contractAccessGuard, ElectronicInvoiceRepository invoiceRepository) {
        this.uploadChecks = uploadChecks;
        this.parser = parser;
        this.invoiceService = invoiceService;
        this.counterpartiesRepository = counterpartiesRepository;
        this.contractsRepository = contractsRepository;
        this.financialValuesRepository = financialValuesRepository;
        this.contractAccessGuard = contractAccessGuard;
        this.invoiceRepository = invoiceRepository;
    }

    /** Stores what it can and reports on every invoice of the batch, in its order. */
    public List<InvoiceBatchItemDTO> upload(List<MultipartFile> files) throws IOException {
        List<BatchFile> batch = uploadChecks.invoiceBatch(files);
        UUID orgId = TenantContext.require();
        // null: an admin, every contract; otherwise only the responsabile's own.
        UUID scope = contractAccessGuard.managerScope();
        List<Counterparty> counterparties = counterpartiesRepository.findAllByOrganizationId(orgId);
        List<InvoiceBatchItemDTO> report = new ArrayList<>(batch.size());
        for (BatchFile file : batch) {
            report.add(one(file, orgId, scope, counterparties));
        }
        return report;
    }

    private InvoiceBatchItemDTO one(BatchFile file, UUID orgId, UUID scope, List<Counterparty> counterparties) {
        byte[] xml;
        FatturaPaInvoiceData parsed;
        try {
            xml = uploadChecks.fatturaPaContent(file.name(), file.bytes());
            parsed = parser.parse(xml);
        } catch (UnsafeFileException e) {
            return refused(file, InvoiceBatchStatus.REFUSED, "Rifiutata dall'antivirus");
        } catch (RuntimeException e) {
            return refused(file, InvoiceBatchStatus.UNREADABLE, readable(e, "Non è una fattura FatturaPA leggibile"));
        }

        // Before looking for the supplier: an invoice already in BCM is skipped, not
        // reported as "add the supplier" because its counterparty lacks a VAT number.
        // Org-wide, the same check a single upload makes (ElectronicInvoiceService).
        if (invoiceRepository.existsByOrgIdAndSupplierVatNumberAndInvoiceNumberAndDocumentType(
                orgId, parsed.supplierVatNumber(), parsed.invoiceNumber(), parsed.documentType())) {
            return item(file, InvoiceBatchStatus.DUPLICATE, "Già caricata", parsed, null, null);
        }

        String key = CounterpartyService.vatKey(parsed.supplierVatNumber());
        Optional<Counterparty> supplier = key == null ? Optional.empty()
                : counterparties.stream().filter(c -> key.equals(CounterpartyService.vatKey(c.getVatNumber()))).findFirst();
        if (supplier.isEmpty()) {
            return item(file, InvoiceBatchStatus.NO_CONTRACT,
                    "Nessuna controparte con la partita IVA " + parsed.supplierVatNumber()
                            + ": aggiungi il fornitore e il suo contratto, poi caricala lì",
                    parsed, null, null);
        }
        UUID counterpartyId = supplier.get().getId();
        List<Contracts> candidates = candidates(counterpartyId, orgId, scope, parsed.invoiceDate());
        if (candidates.isEmpty()) {
            String whose = scope == null ? "" : " assegnato a te";
            return item(file, InvoiceBatchStatus.NO_CONTRACT,
                    "Nessun contratto" + whose + " con " + supplier.get().getName() + " in vigore alla data della fattura",
                    parsed, null, counterpartyId);
        }
        if (candidates.size() > 1) {
            candidates = byExpectedAmount(candidates, parsed);
        }
        if (candidates.size() != 1) {
            return item(file, InvoiceBatchStatus.AMBIGUOUS,
                    "Più contratti con " + supplier.get().getName() + ": caricala nel contratto giusto",
                    parsed, null, counterpartyId);
        }

        Contracts contract = candidates.get(0);
        try {
            ElectronicInvoiceDTO stored = invoiceService.storeCheckedInvoice(contract.getId(), file.name(), xml, parsed);
            return new InvoiceBatchItemDTO(file.name(), InvoiceBatchStatus.ASSIGNED, null, parsed.supplierName(),
                    parsed.supplierVatNumber(), parsed.invoiceNumber(), parsed.invoiceDate(), taxable(parsed),
                    contract.getId(), contract.getContractNumber(), counterpartyId, stored.ibanChanged());
        } catch (DuplicateInvoiceException e) {
            return item(file, InvoiceBatchStatus.DUPLICATE, "Già caricata", parsed, contract, counterpartyId);
        } catch (AccessDeniedException e) {
            return item(file, InvoiceBatchStatus.NO_CONTRACT, "Nessun contratto assegnato a te con questo fornitore",
                    parsed, null, counterpartyId);
        } catch (IOException | RuntimeException e) {
            return item(file, InvoiceBatchStatus.REFUSED, readable(e, "Caricamento non riuscito"), parsed, null,
                    counterpartyId);
        }
    }

    /**
     * The supplier's contracts the caller may reach that were in force on the
     * invoice date; if none, its active ones (a late or early invoice).
     */
    private List<Contracts> candidates(UUID counterpartyId, UUID orgId, UUID scope, LocalDate date) {
        List<Contracts> reachable = contractsRepository.findByCounterparty_IdAndOrganization_Id(counterpartyId, orgId)
                .stream()
                .filter(c -> c.getStatus() != ContractStatus.CANCELLED && c.getStatus() != ContractStatus.DRAFT)
                .filter(c -> scope == null || (c.getManager() != null && scope.equals(c.getManager().getId())))
                .toList();
        List<Contracts> inForce = reachable.stream().filter(c -> covers(c, date)).toList();
        return inForce.isEmpty()
                ? reachable.stream().filter(c -> c.getStatus() == ContractStatus.ACTIVE).toList()
                : inForce;
    }

    static boolean covers(Contracts contract, LocalDate date) {
        if (date == null) {
            return false;
        }
        boolean started = contract.getStartDate() == null || !date.isBefore(contract.getStartDate());
        boolean notEnded = contract.getEndDate() == null || !date.isAfter(contract.getEndDate());
        return started && notEnded;
    }

    /** Of several contracts, those expecting this amount in the invoice's month. */
    private List<Contracts> byExpectedAmount(List<Contracts> contracts, FatturaPaInvoiceData parsed) {
        BigDecimal amount = taxable(parsed);
        LocalDate date = parsed.invoiceDate();
        if (amount == null || date == null || amount.signum() <= 0) {
            return contracts;
        }
        double target = amount.doubleValue();
        return contracts.stream()
                .filter(c -> financialValuesRepository.findByContractId(c.getId()).stream().anyMatch(v ->
                        v.getYear() == date.getYear() && v.getMonth() == date.getMonthValue()
                                && Math.abs(v.getFinancialAmount() - target) <= target * AMOUNT_TOLERANCE))
                .toList();
    }

    private static BigDecimal taxable(FatturaPaInvoiceData parsed) {
        return parsed.taxableAmount() != null ? parsed.taxableAmount() : parsed.totalAmount();
    }

    private static InvoiceBatchItemDTO item(BatchFile file, InvoiceBatchStatus status, String message,
            FatturaPaInvoiceData parsed, Contracts contract, UUID counterpartyId) {
        return new InvoiceBatchItemDTO(file.name(), status, message, parsed.supplierName(), parsed.supplierVatNumber(),
                parsed.invoiceNumber(), parsed.invoiceDate(), taxable(parsed),
                contract == null ? null : contract.getId(), contract == null ? null : contract.getContractNumber(),
                counterpartyId, false);
    }

    private static InvoiceBatchItemDTO refused(BatchFile file, InvoiceBatchStatus status, String message) {
        return new InvoiceBatchItemDTO(file.name(), status, message, null, null, null, null, null, null, null, null, false);
    }

    /**
     * The exception's own message when it is one written for the user: BCM's
     * checks throw IllegalArgumentException (exactly that class: a
     * NumberFormatException's message is Java's) or the plan's limit, in
     * Italian. Anything else (the antivirus, the schema, a bug) gets the
     * fallback, so no technical text reaches the report.
     */
    static String readable(Exception e, String fallback) {
        boolean forTheUser = e.getClass() == IllegalArgumentException.class || e instanceof TierLimitExceededException;
        String message = e.getMessage();
        return forTheUser && message != null && !message.isBlank() && message.length() <= 200 ? message : fallback;
    }
}
