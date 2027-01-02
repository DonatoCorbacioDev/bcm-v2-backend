/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.UUID;
import java.math.BigDecimal;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import com.donatodev.bcm_backend.util.AuthenticatedUserUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.ConfirmInvoiceMatchRequest;
import com.donatodev.bcm_backend.dto.ElectronicInvoiceDTO;
import com.donatodev.bcm_backend.dto.FatturaPaInvoiceData;
import com.donatodev.bcm_backend.dto.InvoiceLineItemDTO;
import com.donatodev.bcm_backend.dto.UpdateInvoicePaymentDetailsRequest;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.entity.InvoiceLineItem;
import com.donatodev.bcm_backend.exception.ContractNotFoundException;
import com.donatodev.bcm_backend.exception.DuplicateInvoiceException;
import com.donatodev.bcm_backend.mapper.CounterpartyMapper;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.upload.UploadChecks;
import com.donatodev.bcm_backend.util.IbanValidator;
import com.donatodev.bcm_backend.util.SafeFileName;

@Service
public class ElectronicInvoiceService {

    private static final Logger logger = LoggerFactory.getLogger(ElectronicInvoiceService.class);
    /** The type every invoice is served with: stored files are XML (checked at upload). */
    static final String XML_CONTENT_TYPE = "application/xml";
    private static final String INVOICE_NOT_FOUND = "Fattura ID %s non trovata per il contratto %s";
    private static final String CRLF_REGEX = "[\r\n]";

    @Value("${app.backend-base-url:http://localhost:8090/api/v1}")
    private String backendBaseUrl;

    private final ElectronicInvoiceRepository invoiceRepository;
    private final ContractAccessGuard contractAccessGuard;
    private final LocalStorageService localStorageService;
    private final StoredFileDeletions fileDeletions;
    private final FatturaPaXmlParserService fatturaPaXmlParserService;
    private final InvoiceMatchingService invoiceMatchingService;
    private final UploadChecks uploadChecks;
    private final StorageQuotaService storageQuota;
    private final IbanCheck ibanCheck;
    private final CounterpartiesRepository counterpartiesRepository;

    public ElectronicInvoiceService(ElectronicInvoiceRepository invoiceRepository,
                                     ContractAccessGuard contractAccessGuard,
                                     LocalStorageService localStorageService,
                                     StoredFileDeletions fileDeletions,
                                     FatturaPaXmlParserService fatturaPaXmlParserService,
                                     InvoiceMatchingService invoiceMatchingService,
                                     UploadChecks uploadChecks,
                                     StorageQuotaService storageQuota,
                                     IbanCheck ibanCheck,
                                     CounterpartiesRepository counterpartiesRepository) {
        this.storageQuota = storageQuota;
        this.counterpartiesRepository = counterpartiesRepository;
        this.ibanCheck = ibanCheck;
        this.invoiceRepository = invoiceRepository;
        this.contractAccessGuard = contractAccessGuard;
        this.localStorageService = localStorageService;
        this.fileDeletions = fileDeletions;
        this.fatturaPaXmlParserService = fatturaPaXmlParserService;
        this.invoiceMatchingService = invoiceMatchingService;
        this.uploadChecks = uploadChecks;
    }

    // READ COMMITTED: the stored files are summed after locking the organization (QuotaTransactions).
    @Transactional(rollbackFor = IOException.class, isolation = Isolation.READ_COMMITTED)
    public ElectronicInvoiceDTO uploadInvoice(UUID contractId, MultipartFile file) throws IOException {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);

        byte[] bytes = uploadChecks.fatturaPa(file);
        return store(contract, file.getOriginalFilename(), bytes, fatturaPaXmlParserService.parse(bytes));
    }

    /**
     * Stores one invoice of a batch in the contract chosen for it: the XML is
     * already checked (UploadChecks.fatturaPaContent) and parsed. The same
     * scope, duplicate, quota and matching rules as a single upload.
     */
    @Transactional(rollbackFor = IOException.class, isolation = Isolation.READ_COMMITTED)
    public ElectronicInvoiceDTO storeCheckedInvoice(UUID contractId, String fileName, byte[] xml,
            FatturaPaInvoiceData parsed) throws IOException {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        return store(contract, fileName, xml, parsed);
    }

    private ElectronicInvoiceDTO store(Contracts contract, String fileName, byte[] bytes, FatturaPaInvoiceData parsed)
            throws IOException {
        UUID contractId = contract.getId();
        UUID orgId = TenantContext.require();

        if (invoiceRepository.existsByOrgIdAndSupplierVatNumberAndInvoiceNumberAndDocumentType(
                orgId, parsed.supplierVatNumber(), parsed.invoiceNumber(), parsed.documentType())) {
            throw new DuplicateInvoiceException(
                    "Questa fattura risulta già caricata (fornitore, numero e tipo documento coincidono)");
        }

        contractAccessGuard.lockForNewFile(contractId);
        // Before a byte is written: a full quota leaves nothing on disk.
        storageQuota.requireRoom(orgId, bytes.length);
        String storagePath = localStorageService.storeInvoice(orgId, contractId, bytes);
        // No row will point at the file if the transaction rolls back.
        fileDeletions.deleteOnRollback(storagePath);

        ElectronicInvoice invoice = ElectronicInvoice.builder()
                .contract(contract)
                .storagePath(storagePath)
                .fileName(SafeFileName.of(withoutSignedExtension(fileName), ".xml", "fattura.xml"))
                .fileSize((long) bytes.length)
                .contentType(XML_CONTENT_TYPE)
                .orgId(orgId)
                .supplierName(parsed.supplierName())
                .supplierVatNumber(parsed.supplierVatNumber())
                .documentType(parsed.documentType())
                .invoiceNumber(parsed.invoiceNumber())
                .invoiceDate(parsed.invoiceDate())
                .totalAmount(parsed.totalAmount())
                .taxableAmount(parsed.taxableAmount())
                .vatAmount(parsed.vatAmount())
                .currency(parsed.currency())
                .supplierIban(parsed.supplierIban())
                .supplierBic(parsed.supplierBic())
                .paymentDueDate(parsed.paymentDueDate())
                .paymentMethod(storedPaymentMethod(parsed.paymentMethod()))
                .paymentInstallments(parsed.paymentInstallments())
                .paymentAmount(parsed.paymentAmount())
                .build();
        invoice.setLineItems(toLineItemEntities(parsed.lineItems(), invoice));
        invoice = invoiceRepository.save(invoice);

        try {
            invoiceMatchingService.computeSuggestion(invoice);
            invoice = invoiceRepository.save(invoice);
        } catch (RuntimeException e) {
            String safeMessage = e.getMessage() == null ? null : e.getMessage().replaceAll(CRLF_REGEX, "_");
            // The invoice carries the uploaded file's name: its id is cleaned like the message (CRLF_INJECTION_LOGS).
            String safeId = String.valueOf(invoice.getId()).replaceAll(CRLF_REGEX, "_");
            logger.warn("Invoice match suggestion failed for invoice {}: {}", safeId, safeMessage);
        }

        fillCounterpartyVat(contract.getCounterparty(), parsed, orgId);
        fillCounterpartyAddress(contract.getCounterparty(), parsed);
        return toDTO(invoice);
    }

    @Transactional(readOnly = true)
    public List<ElectronicInvoiceDTO> getInvoices(UUID contractId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        // Once for the list: every invoice here has the same supplier.
        boolean differentIbans = ibanCheck.hasDifferentIbans(contract.getCounterparty());
        return invoiceRepository.findByContractIdOrderByUploadedAtDesc(contractId)
                .stream()
                .map(invoice -> toDTO(invoice, differentIbans))
                .toList();
    }

    @Transactional(readOnly = true)
    public ElectronicInvoiceDTO getInvoice(UUID contractId, UUID invoiceId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ElectronicInvoice invoice = invoiceRepository.findByIdAndContractId(invoiceId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(INVOICE_NOT_FOUND, invoiceId, contractId)));
        return toDTO(invoice);
    }

    @Transactional(readOnly = true)
    public FileDownload downloadInvoice(UUID contractId, UUID invoiceId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ElectronicInvoice invoice = invoiceRepository.findByIdAndContractId(invoiceId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(INVOICE_NOT_FOUND, invoiceId, contractId)));

        byte[] bytes = localStorageService.readDocument(invoice.getStoragePath());
        return new FileDownload(bytes, invoice.getFileName(), XML_CONTENT_TYPE);
    }

    @Transactional
    public void deleteInvoice(UUID contractId, UUID invoiceId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ElectronicInvoice invoice = invoiceRepository.findByIdAndContractId(invoiceId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(INVOICE_NOT_FOUND, invoiceId, contractId)));

        // A paid invoice stays: deleted and uploaded again, it would no longer be
        // in its batch and could be paid a second time (BUSINESS_RULES.md).
        if (invoice.getSepaBatch() != null) {
            throw new IllegalArgumentException("La fattura è già inclusa in un pagamento SEPA e non può essere eliminata");
        }

        // The row first, the file once that is committed (see ContractDocumentService).
        String storagePath = invoice.getStoragePath();
        invoiceRepository.delete(invoice);
        fileDeletions.deleteAfterCommit(storagePath);
    }

    @Transactional
    public ElectronicInvoiceDTO updatePaymentDetails(UUID contractId, UUID invoiceId, UpdateInvoicePaymentDetailsRequest request) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ElectronicInvoice invoice = invoiceRepository.findByIdAndContractId(invoiceId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(INVOICE_NOT_FOUND, invoiceId, contractId)));

        if (invoice.getSepaBatch() != null) {
            throw new IllegalArgumentException("La fattura è già inclusa in un pagamento SEPA e non può più essere modificata");
        }

        if (request.supplierIban() != null) {
            String normalizedIban = request.supplierIban().replace(" ", "").toUpperCase(Locale.ROOT);
            if (!normalizedIban.isEmpty() && !IbanValidator.isValid(normalizedIban)) {
                throw new IllegalArgumentException("IBAN non valido");
            }
            invoice.setSupplierIban(normalizedIban.isEmpty() ? null : normalizedIban);
        }
        if (request.supplierBic() != null) {
            String normalizedBic = request.supplierBic().replace(" ", "").toUpperCase(Locale.ROOT);
            invoice.setSupplierBic(normalizedBic.isEmpty() ? null : normalizedBic);
        }
        invoice.setPaymentDueDate(request.paymentDueDate());

        return toDTO(invoiceRepository.save(invoice));
    }

    @Transactional
    public ElectronicInvoiceDTO confirmMatch(UUID contractId, UUID invoiceId, ConfirmInvoiceMatchRequest request) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ElectronicInvoice invoice = invoiceRepository.findByIdAndContractId(invoiceId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(INVOICE_NOT_FOUND, invoiceId, contractId)));

        UUID financialValueId = request != null ? request.financialValueId() : null;
        String username = AuthenticatedUserUtils.getUsernameOrThrow();
        return toDTO(invoiceMatchingService.confirmMatch(invoice, financialValueId, username));
    }

    @Transactional
    public ElectronicInvoiceDTO rejectMatch(UUID contractId, UUID invoiceId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ElectronicInvoice invoice = invoiceRepository.findByIdAndContractId(invoiceId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(INVOICE_NOT_FOUND, invoiceId, contractId)));

        return toDTO(invoiceMatchingService.rejectMatch(invoice));
    }

    @Transactional
    public List<ElectronicInvoiceDTO> recomputeMatches(UUID contractId) {
        contractAccessGuard.checkManagerCanAccess(contractAccessGuard.getContractInScope(contractId));
        return invoiceMatchingService.recomputeForContract(contractId).stream().map(this::toDTO).toList();
    }

    /**
     * A counterparty created without a VAT number takes the one of the first
     * invoice loaded into its contract: without it, a batch upload could never
     * find that supplier. Not when another counterparty of the organization
     * already has it, the same rule as the counterparty form (no two cards for
     * one company).
     */
    void fillCounterpartyVat(Counterparty counterparty, FatturaPaInvoiceData parsed, UUID orgId) {
        if (counterparty == null || !isBlank(counterparty.getVatNumber())) {
            return;
        }
        String key = CounterpartyService.vatKey(parsed.supplierVatNumber());
        if (key == null) {
            return;
        }
        boolean taken = counterpartiesRepository.findAllByOrganizationId(orgId).stream()
                .anyMatch(other -> key.equals(CounterpartyService.vatKey(other.getVatNumber())));
        if (!taken) {
            counterparty.setVatNumber(parsed.supplierVatNumber().trim());
        }
    }

    /**
     * Fills in the supplier's address from its invoice, so nobody types what
     * the invoice already says. Only when the invoice's VAT number is the
     * counterparty's own (an invoice uploaded on the wrong contract must not
     * rewrite another company's data), and only the fields still empty:
     * whatever a person entered is never overwritten. The counterparty is a
     * managed entity: the change is saved with the invoice's transaction.
     */
    static void fillCounterpartyAddress(Counterparty counterparty, FatturaPaInvoiceData parsed) {
        FatturaPaInvoiceData.SupplierAddress address = parsed.supplierAddress();
        if (counterparty == null || address == null) {
            return;
        }
        String counterpartyVat = InvoiceMatchingService.normalizeVat(counterparty.getVatNumber());
        if (counterpartyVat == null || !counterpartyVat.equals(InvoiceMatchingService.normalizeVat(parsed.supplierVatNumber()))) {
            return;
        }
        if (isBlank(counterparty.getAddress())) counterparty.setAddress(address.street());
        if (isBlank(counterparty.getPostalCode())) counterparty.setPostalCode(address.postalCode());
        if (isBlank(counterparty.getCity())) counterparty.setCity(address.city());
        if (isBlank(counterparty.getProvince())) counterparty.setProvince(CounterpartyMapper.upperOrNull(address.province()));
        if (isBlank(counterparty.getCountry())) counterparty.setCountry(CounterpartyMapper.upperOrNull(address.country()));
    }

    /** "" for an invoice that states no method: read, unlike a null never looked at (see the backfill). */
    static String storedPaymentMethod(String parsed) {
        return parsed == null ? "" : parsed.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private ElectronicInvoiceDTO toDTO(ElectronicInvoice invoice) {
        return toDTO(invoice, ibanCheck.hasDifferentIbans(invoice.getContract().getCounterparty()));
    }

    private ElectronicInvoiceDTO toDTO(ElectronicInvoice invoice, boolean differentIbans) {
        String downloadUrl = String.format("%s/contracts/%s/invoices/%s/download",
                backendBaseUrl, invoice.getContract().getId(), invoice.getId());
        return new ElectronicInvoiceDTO(
                invoice.getId(),
                invoice.getContract().getId(),
                invoice.getFileName(),
                invoice.getFileSize(),
                invoice.getUploadedAt(),
                downloadUrl,
                invoice.getSupplierName(),
                invoice.getSupplierVatNumber(),
                invoice.getDocumentType(),
                invoice.getInvoiceNumber(),
                invoice.getInvoiceDate(),
                invoice.getTotalAmount(),
                invoice.getCurrency(),
                toLineItemDTOs(invoice.getLineItems()),
                IbanValidator.maskNullable(invoice.getSupplierIban()),
                IbanValidator.maskNullable(invoice.getSupplierBic()),
                invoice.getPaymentDueDate(),
                invoice.getSepaBatch() != null ? invoice.getSepaBatch().getId() : null,
                invoice.getMatchStatus(),
                invoice.getMatchedFinancialValue() != null ? invoice.getMatchedFinancialValue().getId() : null,
                invoice.getMatchConfidence(),
                invoice.getMatchedAt(),
                invoice.getMatchedByUser() != null ? invoice.getMatchedByUser().getUsername() : null,
                invoice.getTaxableAmount(),
                invoice.getVatAmount(),
                expectedAmount(invoice),
                amountDifference(invoice),
                // Same check as the home page's IBAN alerts and the SEPA payment, so the three never disagree.
                IbanCheck.needsCheck(invoice, invoice.getContract().getCounterparty(), differentIbans),
                invoice.getPaymentMethod(),
                invoice.getPaymentInstallments(),
                invoice.getPaymentAmount());
    }

    /** The amount the contract expected for the period the invoice is matched (or suggested) to. */
    private static BigDecimal expectedAmount(ElectronicInvoice invoice) {
        return invoice.getMatchedFinancialValue() != null
                ? BigDecimal.valueOf(invoice.getMatchedFinancialValue().getFinancialAmount()).setScale(2, java.math.RoundingMode.HALF_UP)
                : null;
    }

    /**
     * Invoice taxable amount minus the expected one, to be checked by a
     * person (a difference can be a valid variation, not an error). Not given
     * for a credit note, which is not an instalment.
     */
    static BigDecimal amountDifference(ElectronicInvoice invoice) {
        BigDecimal expected = expectedAmount(invoice);
        BigDecimal actual = invoice.comparableAmount();
        if (expected == null || actual == null || ElectronicInvoice.CREDIT_NOTE.equals(invoice.getDocumentType())) {
            return null;
        }
        return actual.subtract(expected);
    }

    private List<InvoiceLineItem> toLineItemEntities(List<InvoiceLineItemDTO> dtos, ElectronicInvoice invoice) {
        // Mutable on purpose: Hibernate wraps this in a PersistentBag and needs
        // to clear()/repopulate it on a later merge (e.g. the second save() in
        // uploadInvoice, after computeSuggestion sets the match fields) -- an
        // immutable list here throws UnsupportedOperationException at that point.
        return dtos.stream()
                .map(dto -> InvoiceLineItem.builder()
                        .invoice(invoice)
                        .lineNumber(dto.lineNumber())
                        .description(dto.description())
                        .quantity(dto.quantity())
                        .unitOfMeasure(dto.unitOfMeasure())
                        .unitPrice(dto.unitPrice())
                        .totalPrice(dto.totalPrice())
                        .vatRate(dto.vatRate())
                        .build())
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private List<InvoiceLineItemDTO> toLineItemDTOs(List<InvoiceLineItem> lineItems) {
        return lineItems.stream()
                .map(item -> new InvoiceLineItemDTO(
                        item.getLineNumber(),
                        item.getDescription(),
                        item.getQuantity(),
                        item.getUnitOfMeasure(),
                        item.getUnitPrice(),
                        item.getTotalPrice(),
                        item.getVatRate()))
                .toList();
    }

    /** "IT0123_00001.xml.p7m" is stored as the XML inside it: "IT0123_00001.xml". */
    static String withoutSignedExtension(String name) {
        if (name == null) {
            return null;
        }
        return name.toLowerCase(java.util.Locale.ROOT).endsWith(UploadChecks.SIGNED_EXTENSION)
                ? name.substring(0, name.length() - UploadChecks.SIGNED_EXTENSION.length())
                : name;
    }
}
