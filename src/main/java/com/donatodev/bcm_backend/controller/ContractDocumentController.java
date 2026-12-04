/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.controller;

import com.donatodev.bcm_backend.security.CostlyOperation;
import com.donatodev.bcm_backend.security.ExperimentalAi;
import com.donatodev.bcm_backend.security.DisabledInPublicDemo;
import java.util.UUID;
import java.io.IOException;
import java.util.List;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.dto.ContractDocumentDTO;
import com.donatodev.bcm_backend.dto.ContractTermsDTO;
import com.donatodev.bcm_backend.dto.DocumentAnalysisDTO;
import com.donatodev.bcm_backend.dto.DocumentDiffDTO;
import com.donatodev.bcm_backend.service.ContractDocumentService;
import com.donatodev.bcm_backend.service.FileDownload;

@RestController
@RequestMapping("/contracts/{contractId}/documents")
public class ContractDocumentController {

    private final ContractDocumentService documentService;

    public ContractDocumentController(ContractDocumentService documentService) {
        this.documentService = documentService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @CostlyOperation(CostlyOperation.Cost.HEAVY)
    public ResponseEntity<ContractDocumentDTO> uploadDocument(
            @PathVariable UUID contractId,
            @RequestParam("file") MultipartFile file) throws IOException {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(documentService.uploadDocument(contractId, file));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<List<ContractDocumentDTO>> getDocuments(@PathVariable UUID contractId) {
        return ResponseEntity.ok(documentService.getDocuments(contractId));
    }

    @PostMapping(value = "/{documentId}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @CostlyOperation(CostlyOperation.Cost.HEAVY)
    public ResponseEntity<ContractDocumentDTO> uploadNewVersion(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId,
            @RequestParam("file") MultipartFile file) throws IOException {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(documentService.uploadNewVersion(contractId, documentId, file));
    }

    @GetMapping("/{documentId}/versions")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<List<ContractDocumentDTO>> getVersions(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId) {
        return ResponseEntity.ok(documentService.getVersions(contractId, documentId));
    }

    @GetMapping("/{documentId}/diff/{otherDocumentId}")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<DocumentDiffDTO> diffVersions(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId,
            @PathVariable UUID otherDocumentId) {
        return ResponseEntity.ok(documentService.diffDocuments(contractId, documentId, otherDocumentId));
    }

    @GetMapping("/{documentId}/download")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<byte[]> downloadDocument(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId) {
        FileDownload download = documentService.downloadDocument(contractId, documentId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(download.fileName()).build());
        headers.setContentType(MediaType.parseMediaType(download.contentType()));
        return ResponseEntity.ok().headers(headers).body(download.bytes());
    }

    @GetMapping("/{documentId}/terms")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ContractTermsDTO> readTerms(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId) {
        return ResponseEntity.ok(documentService.readTerms(contractId, documentId));
    }

    /**
     * Queues the local model's reading of the document's renewal terms; the
     * answer is the terms as they stand, the reading's progress in aiStatus.
     * Off by default and in the public demo: then it only reads the terms.
     */
    @PostMapping("/{documentId}/terms/analysis")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @CostlyOperation(CostlyOperation.Cost.LLM)
    @DisabledInPublicDemo
    public ResponseEntity<ContractTermsDTO> requestTermsAnalysis(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId) {
        return ResponseEntity.ok(documentService.requestTermsAnalysis(contractId, documentId));
    }

    @PostMapping("/{documentId}/extract")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @CostlyOperation(CostlyOperation.Cost.HEAVY)
    public ResponseEntity<DocumentAnalysisDTO> extractText(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId) {
        return ResponseEntity.ok(documentService.extractText(contractId, documentId));
    }

    @PostMapping("/{documentId}/analyze-clause-risk")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @ExperimentalAi
    @CostlyOperation(CostlyOperation.Cost.LLM)
    public ResponseEntity<String> analyzeClauseRisk(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId) {
        return documentService.analyzeClauseRisk(contractId, documentId);
    }

    @DeleteMapping("/{documentId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> deleteDocument(
            @PathVariable UUID contractId,
            @PathVariable UUID documentId) {
        documentService.deleteDocument(contractId, documentId);
        return ResponseEntity.noContent().build();
    }
}
