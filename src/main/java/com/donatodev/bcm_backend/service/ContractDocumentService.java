/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.UUID;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.ContractDocumentDTO;
import com.donatodev.bcm_backend.dto.DiffLineDTO;
import com.donatodev.bcm_backend.dto.ContractTermsDTO;
import com.donatodev.bcm_backend.dto.DocumentAnalysisDTO;
import com.donatodev.bcm_backend.dto.DocumentDiffDTO;
import com.donatodev.bcm_backend.entity.ContractDocument;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.exception.ContractNotFoundException;
import com.donatodev.bcm_backend.repository.ContractDocumentRepository;
import com.donatodev.bcm_backend.security.CostlyOperation;
import com.donatodev.bcm_backend.security.CostlyOperationLimiter;
import com.donatodev.bcm_backend.upload.UploadChecks;
import com.donatodev.bcm_backend.util.SafeFileName;
import com.github.difflib.text.DiffRow;
import com.github.difflib.text.DiffRowGenerator;

@Service
public class ContractDocumentService {

    private static final Logger logger = LoggerFactory.getLogger(ContractDocumentService.class);

    /**
     * The type every document is served with: stored files are PDFs (checked
     * at upload), whatever type the browser declared when sending them.
     */
    static final String PDF_CONTENT_TYPE = "application/pdf";
    private static final String FALLBACK_NAME = "documento.pdf";
    private static final String DOC_NOT_FOUND = "Documento ID %s non trovato per il contratto %s";
    private static final String LINE_SPLIT_REGEX = "\\r\\n|\\r|\\n";
    private static final String CRLF_REGEX = "[\r\n]";

    @Value("${app.backend-base-url:http://localhost:8090/api/v1}")
    private String backendBaseUrl;

    private final ContractDocumentRepository documentRepository;
    private final ContractAccessGuard contractAccessGuard;
    private final LocalStorageService localStorageService;
    private final StoredFileDeletions fileDeletions;
    private final PdfBoxService pdfBoxService;
    private final MlProxyService mlProxyService;
    private final SemanticSearchService semanticSearchService;
    private final ContractTermsExtractor termsExtractor;
    private final UploadChecks uploadChecks;
    private final StorageQuotaService storageQuota;
    private final ContractTermsAnalysisService termsAnalysis;
    private final CostlyOperationLimiter costLimiter;

    public ContractDocumentService(ContractDocumentRepository documentRepository,
                                   ContractAccessGuard contractAccessGuard,
                                   LocalStorageService localStorageService,
                                   StoredFileDeletions fileDeletions,
                                   PdfBoxService pdfBoxService,
                                   MlProxyService mlProxyService,
                                   SemanticSearchService semanticSearchService,
                                   ContractTermsExtractor termsExtractor,
                                   UploadChecks uploadChecks,
                                   StorageQuotaService storageQuota,
                                   ContractTermsAnalysisService termsAnalysis,
                                   CostlyOperationLimiter costLimiter) {
        this.storageQuota = storageQuota;
        this.costLimiter = costLimiter;
        this.termsAnalysis = termsAnalysis;
        this.documentRepository = documentRepository;
        this.contractAccessGuard = contractAccessGuard;
        this.localStorageService = localStorageService;
        this.fileDeletions = fileDeletions;
        this.pdfBoxService = pdfBoxService;
        this.mlProxyService = mlProxyService;
        this.semanticSearchService = semanticSearchService;
        this.termsExtractor = termsExtractor;
        this.uploadChecks = uploadChecks;
    }

    // READ COMMITTED: the stored files are summed after locking the organization (QuotaTransactions).
    @Transactional(rollbackFor = IOException.class, isolation = Isolation.READ_COMMITTED)
    public ContractDocumentDTO uploadDocument(UUID contractId, MultipartFile file) throws IOException {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        byte[] bytes = uploadChecks.pdf(file);

        UUID orgId = TenantContext.require();
        ContractDocument doc = saveNewVersion(contract, orgId, bytes, displayName(file), null, 1);
        return toDTO(doc, 1);
    }

    // READ COMMITTED: the stored files are summed after locking the organization (QuotaTransactions).
    @Transactional(rollbackFor = IOException.class, isolation = Isolation.READ_COMMITTED)
    public ContractDocumentDTO uploadNewVersion(UUID contractId, UUID documentId, MultipartFile file) throws IOException {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        // Who may touch which document comes first: a document of another
        // contract is a 404 whatever file is sent, never a 400 that confirms it exists.
        ContractDocument existing = documentRepository.findByIdAndContractId(documentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, documentId, contractId)));
        byte[] bytes = uploadChecks.pdf(file);

        List<ContractDocument> siblings = documentRepository
                .findByVersionGroupIdOrderByVersionNumberDesc(existing.getVersionGroupId());
        int nextVersion = siblings.isEmpty()
                ? existing.getVersionNumber() + 1
                : siblings.get(0).getVersionNumber() + 1;

        UUID orgId = TenantContext.require();
        ContractDocument doc = saveNewVersion(contract, orgId, bytes, displayName(file),
                existing.getVersionGroupId(), nextVersion);
        return toDTO(doc, siblings.size() + 1);
    }

    @Transactional(readOnly = true)
    public List<ContractDocumentDTO> getVersions(UUID contractId, UUID documentId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);

        ContractDocument existing = documentRepository.findByIdAndContractId(documentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, documentId, contractId)));

        List<ContractDocument> versions = documentRepository
                .findByVersionGroupIdOrderByVersionNumberDesc(existing.getVersionGroupId());
        return versions.stream().map(d -> toDTO(d, versions.size())).toList();
    }

    public DocumentDiffDTO diffDocuments(UUID contractId, UUID fromDocumentId, UUID toDocumentId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);

        ContractDocument from = documentRepository.findByIdAndContractId(fromDocumentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, fromDocumentId, contractId)));
        ContractDocument to = documentRepository.findByIdAndContractId(toDocumentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, toDocumentId, contractId)));

        List<String> oldLines = splitLines(getOrExtractText(from));
        List<String> newLines = splitLines(getOrExtractText(to));

        DiffRowGenerator generator = DiffRowGenerator.create()
                .showInlineDiffs(false)
                .ignoreWhiteSpaces(true)
                .build();
        List<DiffRow> rows = generator.generateDiffRows(oldLines, newLines);

        List<DiffLineDTO> lines = rows.stream()
                .map(row -> new DiffLineDTO(
                        row.getTag().name(),
                        row.getTag() == DiffRow.Tag.INSERT ? null : row.getOldLine(),
                        row.getTag() == DiffRow.Tag.DELETE ? null : row.getNewLine()))
                .toList();

        return new DocumentDiffDTO(from.getId(), from.getFileName(), to.getId(), to.getFileName(), lines);
    }

    @Transactional(readOnly = true)
    public List<ContractDocumentDTO> getDocuments(UUID contractId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);

        List<ContractDocument> all = documentRepository.findByContractIdOrderByUploadedAtDesc(contractId);

        // Only the latest version of each version group is shown in the main
        // list; older versions are reached via getVersions(). Input is already
        // ordered newest-first, so the first document seen per group is both
        // the most recently uploaded and (by construction) the highest version.
        Map<UUID, ContractDocument> latestByGroup = new LinkedHashMap<>();
        Map<UUID, Integer> countByGroup = new HashMap<>();
        for (ContractDocument doc : all) {
            countByGroup.merge(doc.getVersionGroupId(), 1, Integer::sum);
            latestByGroup.putIfAbsent(doc.getVersionGroupId(), doc);
        }

        return latestByGroup.values().stream()
                .map(doc -> toDTO(doc, countByGroup.get(doc.getVersionGroupId())))
                .toList();
    }

    public DocumentAnalysisDTO extractText(UUID contractId, UUID documentId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ContractDocument doc = documentRepository.findByIdAndContractId(documentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, documentId, contractId)));

        byte[] bytes = localStorageService.readDocument(doc.getStoragePath());
        DocumentAnalysisDTO analysis = pdfBoxService.analyzeDocument(doc.getId(), bytes);
        semanticSearchService.generateAndStoreEmbedding(doc, analysis.rawText());
        return analysis;
    }

    /**
     * Renewal, notice and explicit dates read from the document's text, each
     * with its source sentence: by the fixed rules alone, or, with the AI
     * reading on, only where the rules and the local model agree
     * (ContractTermsAnalysisService). Uses the text extracted at upload
     * (backfilled if missing), so no PDF parsing on the usual path.
     */
    @Transactional
    public ContractTermsDTO readTerms(UUID contractId, UUID documentId) {
        ContractDocument doc = documentInScope(contractId, documentId);
        String text = getOrExtractText(doc);
        return termsAnalysis.view(TenantContext.require(), doc.getId(), text, termsExtractor.extract(text));
    }

    /**
     * Queues the local model's reading of the document's terms (about a minute
     * on the server's CPU), then gives the terms as they stand: the reading's
     * progress is in their aiStatus. Without the AI reading, just the terms.
     */
    @Transactional
    public ContractTermsDTO requestTermsAnalysis(UUID contractId, UUID documentId) {
        ContractDocument doc = documentInScope(contractId, documentId);
        String text = getOrExtractText(doc);
        UUID orgId = TenantContext.require();
        if (!text.isBlank()) {
            termsAnalysis.request(orgId, doc.getId(), text);
        }
        return termsAnalysis.view(orgId, doc.getId(), text, termsExtractor.extract(text));
    }

    private ContractDocument documentInScope(UUID contractId, UUID documentId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        return documentRepository.findByIdAndContractId(documentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, documentId, contractId)));
    }

    public ResponseEntity<String> analyzeClauseRisk(UUID contractId, UUID documentId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ContractDocument doc = documentRepository.findByIdAndContractId(documentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, documentId, contractId)));

        byte[] bytes = localStorageService.readDocument(doc.getStoragePath());
        String rawText = pdfBoxService.extractRawText(bytes);
        return mlProxyService.analyzeClauseRisk(rawText);
    }

    @Transactional(readOnly = true)
    public FileDownload downloadDocument(UUID contractId, UUID documentId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ContractDocument doc = documentRepository.findByIdAndContractId(documentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, documentId, contractId)));

        byte[] bytes = localStorageService.readDocument(doc.getStoragePath());
        return new FileDownload(bytes, doc.getFileName(), PDF_CONTENT_TYPE);
    }

    @Transactional
    public void deleteDocument(UUID contractId, UUID documentId) {
        Contracts contract = contractAccessGuard.getContractInScope(contractId);
        contractAccessGuard.checkManagerCanAccess(contract);
        ContractDocument doc = documentRepository.findByIdAndContractId(documentId, contractId)
                .orElseThrow(() -> new ContractNotFoundException(
                        String.format(DOC_NOT_FOUND, documentId, contractId)));

        // The row first, the file once that is committed: deleting the file
        // first would lose it if the transaction then rolled back.
        String storagePath = doc.getStoragePath();
        documentRepository.delete(doc);
        fileDeletions.deleteAfterCommit(storagePath);
    }

    private ContractDocument saveNewVersion(Contracts contract, UUID orgId, byte[] bytes, String fileName,
                                             UUID versionGroupId, int versionNumber) {
        contractAccessGuard.lockForNewFile(contract.getId());
        // Before a byte is written: a full quota leaves nothing on disk.
        storageQuota.requireRoom(orgId, bytes.length);
        String storagePath = localStorageService.storeDocument(orgId, contract.getId(), bytes);
        // No row will point at the file if the transaction rolls back.
        fileDeletions.deleteOnRollback(storagePath);

        ContractDocument doc = documentRepository.save(ContractDocument.builder()
                .contract(contract)
                .storagePath(storagePath)
                .fileName(fileName)
                .fileSize((long) bytes.length)
                .contentType(PDF_CONTENT_TYPE)
                .orgId(orgId)
                .versionGroupId(versionGroupId)
                .versionNumber(versionNumber)
                .extractedText(extractTextBestEffort(bytes))
                .build());

        if (versionGroupId == null) {
            doc.setVersionGroupId(doc.getId());
            doc = documentRepository.save(doc);
        }
        return doc;
    }

    /**
     * Falls back to persisted extractedText; if a document predates the
     * versioning migration (or extraction failed at upload time), extracts
     * on demand and backfills it so the next diff is instant. That reading
     * (OCR included) is charged to the user's HEAVY budget: the endpoints
     * calling this are cheap on the usual path, so they carry no budget of
     * their own.
     */
    private String getOrExtractText(ContractDocument doc) {
        if (doc.getExtractedText() != null) {
            return doc.getExtractedText();
        }
        costLimiter.charge(CostlyOperation.Cost.HEAVY, "ContractDocumentService.getOrExtractText");
        byte[] bytes = localStorageService.readDocument(doc.getStoragePath());
        String text = extractTextBestEffort(bytes);
        if (text != null) {
            doc.setExtractedText(text);
            documentRepository.save(doc);
        }
        return text == null ? "" : text;
    }

    /**
     * Best-effort: OCR/PDFBox failures must not block the upload they ride
     * along with. A null result just means the diff view backfills later,
     * as when both OCR slots were busy (OcrBusyException).
     */
    private String extractTextBestEffort(byte[] bytes) {
        try {
            return pdfBoxService.extractRawText(bytes);
        } catch (Exception e) {
            logger.warn("Text extraction failed at upload time: {}", safeMessage(e));
            return null;
        }
    }

    // Only ever called with getOrExtractText()'s result, which is guaranteed
    // non-null (see its own null-to-"" fallback) — no null check needed here.
    private List<String> splitLines(String text) {
        return text.isEmpty() ? List.of() : Arrays.asList(text.split(LINE_SPLIT_REGEX, -1));
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null ? null : message.replaceAll(CRLF_REGEX, "_");
    }

    /** The name it is shown and downloaded under: the browser's, cleaned (never used on disk). */
    private static String displayName(MultipartFile file) {
        return SafeFileName.of(file.getOriginalFilename(), ".pdf", FALLBACK_NAME);
    }

    private ContractDocumentDTO toDTO(ContractDocument doc, int versionCount) {
        String downloadUrl = String.format("%s/contracts/%s/documents/%s/download",
                backendBaseUrl, doc.getContract().getId(), doc.getId());
        return new ContractDocumentDTO(
                doc.getId(),
                doc.getContract().getId(),
                doc.getFileName(),
                doc.getFileSize(),
                PDF_CONTENT_TYPE,
                doc.getUploadedAt(),
                downloadUrl,
                doc.getVersionGroupId(),
                doc.getVersionNumber(),
                versionCount);
    }
}
