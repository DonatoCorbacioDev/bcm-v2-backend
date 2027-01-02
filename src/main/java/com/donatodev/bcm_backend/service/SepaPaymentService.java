/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import com.donatodev.bcm_backend.util.AuthenticatedUserUtils;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.SepaPaymentBatchDTO;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.SepaPaymentBatch;
import com.donatodev.bcm_backend.exception.ContractNotFoundException;
import com.donatodev.bcm_backend.exception.IbanMismatchException;
import com.donatodev.bcm_backend.entity.PaymentMethods;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.repository.OrganizationRepository;
import com.donatodev.bcm_backend.repository.SepaPaymentBatchRepository;
import com.donatodev.bcm_backend.security.SecurityEvents;
import com.donatodev.bcm_backend.util.IbanValidator;

@Service
public class SepaPaymentService {

    /** Longest contract number kept in the file name. */
    private static final int MAX_FILE_NAME_NUMBER = 60;

    private static final String PAIN_NAMESPACE = "urn:iso:std:iso:20022:tech:xsd:pain.001.001.03";
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final String NOT_PROVIDED = "NOTPROVIDED";
    /** The entity type recorded in the audit log and the security events. */
    private static final String COUNTERPARTY = "Counterparty";
    private static final String BATCH_NOT_FOUND = "Lotto pagamento SEPA ID %s non trovato per il contratto %s";

    private final ContractAccessGuard contractAccessGuard;
    private final ElectronicInvoiceRepository invoiceRepository;
    private final OrganizationRepository organizationRepository;
    private final SepaPaymentBatchRepository batchRepository;
    private final LocalStorageService localStorageService;
    private final CounterpartiesRepository counterpartiesRepository;
    private final AuditLogService auditLogService;
    private final SecurityEvents securityEvents;
    private final IbanCheck ibanCheck;

    public SepaPaymentService(ContractAccessGuard contractAccessGuard,
                               ElectronicInvoiceRepository invoiceRepository,
                               OrganizationRepository organizationRepository,
                               SepaPaymentBatchRepository batchRepository,
                               LocalStorageService localStorageService,
                               CounterpartiesRepository counterpartiesRepository,
                               AuditLogService auditLogService,
                               SecurityEvents securityEvents,
                               IbanCheck ibanCheck) {
        this.securityEvents = securityEvents;
        this.ibanCheck = ibanCheck;
        this.contractAccessGuard = contractAccessGuard;
        this.invoiceRepository = invoiceRepository;
        this.organizationRepository = organizationRepository;
        this.batchRepository = batchRepository;
        this.localStorageService = localStorageService;
        this.counterpartiesRepository = counterpartiesRepository;
        this.auditLogService = auditLogService;
    }

    /**
     * Refuses an invoice the SEPA file must not pay: already in a batch, not
     * paid by bank transfer, without the supplier's IBAN, or in instalments.
     */
    private void checkPayableByTransfer(ElectronicInvoice invoice) {
        if (invoice.getSepaBatch() != null) {
            securityEvents.recordEvent(SecurityEvents.Type.DUPLICATE_PAYMENT_REFUSED, "ElectronicInvoice",
                    invoice.getId(), "invoice already paid by SEPA batch " + invoice.getSepaBatch().getId());
            throw new IllegalArgumentException("La fattura " + invoice.getId() + " è già inclusa in un pagamento SEPA");
        }
        // RiBa and direct debits are collected by the supplier: a transfer
        // on top would pay the invoice twice. Card, cash and the like are
        // paid outside BCM.
        if (!PaymentMethods.paidByTransfer(invoice.getPaymentMethod())) {
            throw new IllegalArgumentException("La fattura " + invoice.getId()
                    + " non si paga con bonifico (modalità " + invoice.getPaymentMethod() + ")");
        }
        if (invoice.getSupplierIban() == null || invoice.getSupplierIban().isBlank()) {
            throw new IllegalArgumentException("La fattura " + invoice.getId() + " non ha un IBAN fornitore");
        }
        // Instalments have their own amounts and due dates: one transfer
        // of the total would pay all of them on the first date.
        if (invoice.getPaymentInstallments() != null && invoice.getPaymentInstallments() > 1) {
            throw new IllegalArgumentException("La fattura " + invoice.getId() + " è divisa in "
                    + invoice.getPaymentInstallments() + " rate e va pagata fuori da BCM, una rata alla volta");
        }
    }

    @Transactional
    public FileDownload createSepaPayment(UUID contractId, List<UUID> invoiceIds, LocalDate requestedExecutionDate) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);

        List<ElectronicInvoice> invoices = invoiceRepository.findByContractIdAndIdIn(contractId, invoiceIds);
        if (invoices.size() != invoiceIds.size()) {
            throw new IllegalArgumentException("Una o più fatture non sono state trovate per questo contratto");
        }

        Organization organization = resolveOrganization();
        if (organization.getIban() == null || organization.getIban().isBlank()) {
            throw new IllegalArgumentException("L'organizzazione non ha un IBAN configurato per i pagamenti SEPA");
        }

        String currency = resolveCurrency(invoices);
        invoices.forEach(this::checkPayableByTransfer);

        checkVerifiedIban(contract, invoices);

        LocalDate executionDate = requestedExecutionDate != null
                ? requestedExecutionDate
                : LocalDate.now(ZoneId.systemDefault());
        if (executionDate.isBefore(LocalDate.now(ZoneId.systemDefault()))) {
            throw new IllegalArgumentException("La data di esecuzione non può essere nel passato");
        }

        // What each invoice asks to be paid, not its total: with a withholding
        // or split payment the supplier is owed less (ImportoPagamento).
        BigDecimal totalAmount = invoices.stream()
                .map(ElectronicInvoice::amountToPay)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        String messageId = "MSG" + UUID.randomUUID().toString().replace("-", "").substring(0, 28).toUpperCase(Locale.ROOT);
        byte[] xmlBytes = buildXml(organization, invoices, currency, executionDate, messageId, totalAmount);

        UUID orgId = TenantContext.require();
        contractAccessGuard.lockForNewFile(contractId);
        String storagePath = localStorageService.storeSepaPayment(orgId, contractId, xmlBytes);
        String fileName = fileNameFor(contract, executionDate);

        SepaPaymentBatch batch = batchRepository.save(SepaPaymentBatch.builder()
                .contract(contract)
                .orgId(orgId)
                .messageId(messageId)
                .executionDate(executionDate)
                .totalAmount(totalAmount)
                .currency(currency)
                .numberOfTransactions(invoices.size())
                .storagePath(storagePath)
                .fileName(fileName)
                .build());

        for (ElectronicInvoice invoice : invoices) {
            invoice.setSepaBatch(batch);
        }
        invoiceRepository.saveAll(invoices);

        return new FileDownload(xmlBytes, fileName, "application/xml");
    }

    /**
     * The name the bank file is saved under: the contract number people know
     * (sepa-NRT-119-2026-12-06.xml), not the internal id. The number is typed
     * by users, so only letters, digits, dot, dash and underscore are kept; a
     * number with none of them falls back to the id.
     */
    static String fileNameFor(Contracts contract, LocalDate executionDate) {
        String number = contract.getContractNumber() == null ? ""
                : contract.getContractNumber().replaceAll("[^A-Za-z0-9._-]+", "-");
        if (number.length() > MAX_FILE_NAME_NUMBER) {
            number = number.substring(0, MAX_FILE_NAME_NUMBER);
        }
        number = trimDashesAndDots(number);
        String label = number.isEmpty() ? String.valueOf(contract.getId()) : number;
        return "sepa-" + label + "-" + executionDate + ".xml";
    }

    /** Drops leading and trailing dashes and dots, in one pass (no regex backtracking). */
    private static String trimDashesAndDots(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isDashOrDot(value.charAt(start))) {
            start++;
        }
        while (end > start && isDashOrDot(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isDashOrDot(char c) {
        return c == '-' || c == '.';
    }

    @Transactional(readOnly = true)
    public List<SepaPaymentBatchDTO> getPayments(UUID contractId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        return batchRepository.findByContractIdOrderByCreatedAtDesc(contractId)
                .stream()
                .map(this::toDTO)
                .toList();
    }

    @Transactional(readOnly = true)
    public FileDownload downloadPayment(UUID contractId, UUID batchId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        SepaPaymentBatch batch = batchRepository.findByIdAndContractId(batchId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(String.format(BATCH_NOT_FOUND, batchId, contractId)));

        byte[] bytes = localStorageService.readDocument(batch.getStoragePath());
        return new FileDownload(bytes, batch.getFileName(), "application/xml");
    }

    private SepaPaymentBatchDTO toDTO(SepaPaymentBatch batch) {
        return new SepaPaymentBatchDTO(
                batch.getId(),
                batch.getContract().getId(),
                batch.getExecutionDate(),
                batch.getTotalAmount(),
                batch.getCurrency(),
                batch.getNumberOfTransactions(),
                batch.getFileName(),
                batch.getCreatedAt());
    }

    /**
     * Guards against invoice-IBAN-swap fraud: the first SEPA payment for a
     * counterparty learns and trusts its supplier IBAN, and only when an
     * administrator generates it (a manager's first payment is refused with
     * {@link IbanMismatchException} until an administrator confirms the IBAN
     * from the counterparty, or generates that first payment); every later payment
     * must match it exactly, or generation is blocked with
     * {@link IbanMismatchException} instead of silently paying whatever the
     * latest invoice XML says. A legitimate IBAN change must go through
     * {@code CounterpartyService#confirmVerifiedIban} first. No-op when the
     * contract has no counterparty (defensive only -- the column is NOT NULL
     * in production).
     */
    private void checkVerifiedIban(Contracts contract, List<ElectronicInvoice> invoices) {
        Counterparty counterparty = contract.getCounterparty();
        if (counterparty == null) {
            return;
        }
        // With no verified IBAN yet, the first payment would make its IBAN the trusted
        // one: not while the supplier's invoices disagree, one may be a fraudster's.
        if (ibanCheck.hasDifferentIbans(counterparty)) {
            logIbanConflictRefused(counterparty);
            throw new IbanMismatchException("Le fatture di \"" + counterparty.getName()
                    + "\" chiedono il pagamento su IBAN diversi: conferma quello giusto dalla scheda"
                    + " controparte prima del primo pagamento");
        }
        for (ElectronicInvoice invoice : invoices) {
            String invoiceIban = invoice.getSupplierIban().replace(" ", "").toUpperCase(Locale.ROOT);
            String verifiedIban = counterparty.getVerifiedIban();
            if (verifiedIban == null) {
                // The first IBAN becomes the trusted one, which only an administrator
                // may change afterwards: so only an administrator may set it. A
                // manager can write an invoice's IBAN (payment details, FatturaPA
                // upload), and would otherwise choose where every later payment goes.
                if (!callerIsAdmin()) {
                    logUnverifiedIbanRefused(counterparty, invoice, invoiceIban);
                    throw new IbanMismatchException("L'IBAN di \"" + counterparty.getName()
                            + "\" non è ancora verificato: chiedi a un amministratore di confermarlo"
                            + " dalla scheda controparte prima del primo pagamento");
                }
                counterparty.setVerifiedIban(invoiceIban);
                counterparty.setVerifiedBic(invoice.getSupplierBic());
                counterparty = counterpartiesRepository.save(counterparty);
                logVerifiedIbanLearned(counterparty, invoiceIban);
            } else if (!verifiedIban.equalsIgnoreCase(invoiceIban)) {
                logIbanMismatchBlocked(counterparty, invoice, verifiedIban, invoiceIban);
                throw new IbanMismatchException("L'IBAN del fornitore nella fattura " + invoice.getId()
                        + " non corrisponde all'IBAN verificato per \"" + counterparty.getName()
                        + "\" — se il fornitore ha davvero cambiato IBAN, confermalo prima dalla scheda controparte");
            }
        }
    }

    private void logIbanConflictRefused(Counterparty counterparty) {
        String username = AuthenticatedUserUtils.getUsernameOrThrow();
        auditLogService.save("SEPA_IBAN_CONFLICT_BLOCKED", COUNTERPARTY, counterparty.getId(), username,
                TenantContext.require(), "SEPA payment refused: the supplier's invoices ask for different IBANs"
                        + " and none is verified yet");
    }

    private void logVerifiedIbanLearned(Counterparty counterparty, String iban) {
        String username = AuthenticatedUserUtils.getUsernameOrThrow();
        String details = "Verified IBAN for counterparty " + counterparty.getId()
                + " auto-learned from first SEPA payment (" + IbanValidator.mask(iban) + ")";
        auditLogService.save("VERIFIED_IBAN_LEARNED", COUNTERPARTY, counterparty.getId(), username,
                TenantContext.require(), details);
    }

    /** The role loaded from the database for this request (CustomUserDetailsService). */
    static boolean callerIsAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private void logUnverifiedIbanRefused(Counterparty counterparty, ElectronicInvoice invoice, String invoiceIban) {
        String details = "SEPA payment refused: invoice " + invoice.getId() + " supplier IBAN ("
                + IbanValidator.mask(invoiceIban) + ") would become the first verified IBAN of counterparty "
                + counterparty.getId() + ", which only an administrator may set";
        // Its own transaction, like the mismatch: the exception that follows rolls back the rest.
        securityEvents.recordEvent(SecurityEvents.Type.SEPA_UNVERIFIED_IBAN_REFUSED, COUNTERPARTY,
                counterparty.getId(), details);
    }

    private void logIbanMismatchBlocked(Counterparty counterparty, ElectronicInvoice invoice,
                                         String verifiedIban, String invoiceIban) {
        String details = "SEPA payment blocked: invoice " + invoice.getId() + " supplier IBAN ("
                + IbanValidator.mask(invoiceIban) + ") does not match verified IBAN ("
                + IbanValidator.mask(verifiedIban) + ") for counterparty " + counterparty.getId();
        // Its own transaction: the IbanMismatchException that follows rolls this one back,
        // and with it, before, the only record that a payment to a changed IBAN was tried.
        securityEvents.recordEvent(SecurityEvents.Type.SEPA_IBAN_MISMATCH_BLOCKED, COUNTERPARTY,
                counterparty.getId(), details);
    }

    private Organization resolveOrganization() {
        UUID orgId = TenantContext.require();
        return organizationRepository.findById(orgId)
                .orElseThrow(() -> new IllegalArgumentException("Organizzazione non trovata"));
    }

    private String resolveCurrency(List<ElectronicInvoice> invoices) {
        String currency = null;
        for (ElectronicInvoice invoice : invoices) {
            String invoiceCurrency = invoice.getCurrency() != null ? invoice.getCurrency() : "EUR";
            if (currency == null) {
                currency = invoiceCurrency;
            } else if (!currency.equals(invoiceCurrency)) {
                throw new IllegalArgumentException("Non è possibile mischiare valute diverse in un unico pagamento SEPA");
            }
        }
        return currency != null ? currency : "EUR";
    }

    private byte[] buildXml(Organization organization, List<ElectronicInvoice> invoices, String currency,
                             LocalDate executionDate, String messageId, BigDecimal totalAmount) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.newDocument();

            Element root = doc.createElementNS(PAIN_NAMESPACE, "Document");
            doc.appendChild(root);

            Element cstmrCdtTrfInitn = append(doc, root, "CstmrCdtTrfInitn");

            Element grpHdr = append(doc, cstmrCdtTrfInitn, "GrpHdr");
            appendText(doc, grpHdr, "MsgId", messageId);
            appendText(doc, grpHdr, "CreDtTm", Instant.now().toString());
            appendText(doc, grpHdr, "NbOfTxs", String.valueOf(invoices.size()));
            appendText(doc, grpHdr, "CtrlSum", totalAmount.toPlainString());
            Element initgPty = append(doc, grpHdr, "InitgPty");
            appendText(doc, initgPty, "Nm", sanitize(organization.getName(), 70));

            Element pmtInf = append(doc, cstmrCdtTrfInitn, "PmtInf");
            appendText(doc, pmtInf, "PmtInfId", "PMT" + messageId.substring(3));
            appendText(doc, pmtInf, "PmtMtd", "TRF");
            appendText(doc, pmtInf, "BtchBookg", "true");
            appendText(doc, pmtInf, "NbOfTxs", String.valueOf(invoices.size()));
            appendText(doc, pmtInf, "CtrlSum", totalAmount.toPlainString());
            Element pmtTpInf = append(doc, pmtInf, "PmtTpInf");
            Element svcLvl = append(doc, pmtTpInf, "SvcLvl");
            appendText(doc, svcLvl, "Cd", "SEPA");
            appendText(doc, pmtInf, "ReqdExctnDt", executionDate.format(DATE_FMT));

            Element dbtr = append(doc, pmtInf, "Dbtr");
            appendText(doc, dbtr, "Nm", sanitize(organization.getName(), 70));
            Element dbtrAcct = append(doc, pmtInf, "DbtrAcct");
            Element dbtrAcctId = append(doc, dbtrAcct, "Id");
            appendText(doc, dbtrAcctId, "IBAN", organization.getIban());
            appendAgent(doc, pmtInf, "DbtrAgt", organization.getBic());
            appendText(doc, pmtInf, "ChrgBr", "SLEV");

            for (ElectronicInvoice invoice : invoices) {
                Element txInf = append(doc, pmtInf, "CdtTrfTxInf");
                Element pmtId = append(doc, txInf, "PmtId");
                String endToEndId = invoice.getInvoiceNumber() != null
                        ? sanitize(invoice.getInvoiceNumber(), 35)
                        : NOT_PROVIDED;
                appendText(doc, pmtId, "EndToEndId", endToEndId.isEmpty() ? NOT_PROVIDED : endToEndId);

                Element amt = append(doc, txInf, "Amt");
                Element instdAmt = append(doc, amt, "InstdAmt");
                BigDecimal invoiceAmount = invoice.amountToPay() != null
                        ? invoice.amountToPay().setScale(2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                instdAmt.setAttribute("Ccy", currency);
                instdAmt.setTextContent(invoiceAmount.toPlainString());

                appendAgent(doc, txInf, "CdtrAgt", invoice.getSupplierBic());

                Element cdtr = append(doc, txInf, "Cdtr");
                appendText(doc, cdtr, "Nm", sanitize(invoice.getSupplierName(), 70));

                Element cdtrAcct = append(doc, txInf, "CdtrAcct");
                Element cdtrAcctId = append(doc, cdtrAcct, "Id");
                appendText(doc, cdtrAcctId, "IBAN", invoice.getSupplierIban());

                Element rmtInf = append(doc, txInf, "RmtInf");
                String remittance = invoice.getInvoiceNumber() != null
                        ? "Fattura " + invoice.getInvoiceNumber()
                        : "Pagamento fattura " + invoice.getId();
                appendText(doc, rmtInf, "Ustrd", sanitize(remittance, 140));
            }

            return serialize(doc);
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("Failed to build SEPA payment XML", e);
        }
    }

    private void appendAgent(Document doc, Element parent, String agentTag, String bic) {
        Element agt = append(doc, parent, agentTag);
        Element finInstnId = append(doc, agt, "FinInstnId");
        if (bic != null && !bic.isBlank()) {
            appendText(doc, finInstnId, "BIC", bic);
        } else {
            Element othr = append(doc, finInstnId, "Othr");
            appendText(doc, othr, "Id", NOT_PROVIDED);
        }
    }

    private Element append(Document doc, Element parent, String tagName) {
        Element element = doc.createElement(tagName);
        parent.appendChild(element);
        return element;
    }

    private void appendText(Document doc, Element parent, String tagName, String text) {
        Element element = doc.createElement(tagName);
        element.setTextContent(text);
        parent.appendChild(element);
    }

    private String sanitize(String input, int maxLen) {
        if (input == null) {
            return "";
        }
        String stripped = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        String sanitized = stripped.replaceAll("[^A-Za-z0-9/\\-?:().,'+ ]", "").trim();
        return sanitized.length() > maxLen ? sanitized.substring(0, maxLen) : sanitized;
    }

    private byte[] serialize(Document doc) {
        try {
            TransformerFactory transformerFactory = TransformerFactory.newInstance();
            transformerFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            Transformer transformer = transformerFactory.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(doc), new StreamResult(out));
            return out.toByteArray();
        } catch (TransformerException e) {
            throw new UncheckedIOException(new IOException("Failed to serialize SEPA payment XML", e));
        }
    }
}
