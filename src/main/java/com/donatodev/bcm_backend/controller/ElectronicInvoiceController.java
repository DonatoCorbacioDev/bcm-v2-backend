/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.controller;

import com.donatodev.bcm_backend.security.CostlyOperation;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.dto.ConfirmInvoiceMatchRequest;
import com.donatodev.bcm_backend.dto.ElectronicInvoiceDTO;
import com.donatodev.bcm_backend.dto.UpdateInvoicePaymentDetailsRequest;
import com.donatodev.bcm_backend.service.ElectronicInvoiceService;
import com.donatodev.bcm_backend.service.FileDownload;
import com.donatodev.bcm_backend.security.DisabledInPublicDemo;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/contracts/{contractId}/invoices")
public class ElectronicInvoiceController {

    private final ElectronicInvoiceService invoiceService;

    public ElectronicInvoiceController(ElectronicInvoiceService invoiceService) {
        this.invoiceService = invoiceService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @CostlyOperation(CostlyOperation.Cost.HEAVY)
    public ResponseEntity<ElectronicInvoiceDTO> uploadInvoice(
            @PathVariable UUID contractId,
            @RequestParam("file") MultipartFile file) throws IOException {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(invoiceService.uploadInvoice(contractId, file));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<List<ElectronicInvoiceDTO>> getInvoices(@PathVariable UUID contractId) {
        return ResponseEntity.ok(invoiceService.getInvoices(contractId));
    }

    @GetMapping("/{invoiceId}")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ElectronicInvoiceDTO> getInvoice(
            @PathVariable UUID contractId,
            @PathVariable UUID invoiceId) {
        return ResponseEntity.ok(invoiceService.getInvoice(contractId, invoiceId));
    }

    @GetMapping("/{invoiceId}/download")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<byte[]> downloadInvoice(
            @PathVariable UUID contractId,
            @PathVariable UUID invoiceId) {
        FileDownload download = invoiceService.downloadInvoice(contractId, invoiceId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(download.fileName()).build());
        headers.setContentType(MediaType.parseMediaType(download.contentType()));
        return ResponseEntity.ok().headers(headers).body(download.bytes());
    }

    @DeleteMapping("/{invoiceId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> deleteInvoice(
            @PathVariable UUID contractId,
            @PathVariable UUID invoiceId) {
        invoiceService.deleteInvoice(contractId, invoiceId);
        return ResponseEntity.noContent().build();
    }

    @DisabledInPublicDemo
    @PatchMapping("/{invoiceId}/payment-details")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ElectronicInvoiceDTO> updatePaymentDetails(
            @PathVariable UUID contractId,
            @PathVariable UUID invoiceId,
            @Valid @RequestBody UpdateInvoicePaymentDetailsRequest request) {
        return ResponseEntity.ok(invoiceService.updatePaymentDetails(contractId, invoiceId, request));
    }

    @PostMapping("/{invoiceId}/match/confirm")
    // A responsabile too, on the contracts assigned to them: they know that
    // supplier best. The service refuses anyone else's (checkManagerCanAccess).
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ElectronicInvoiceDTO> confirmMatch(
            @PathVariable UUID contractId,
            @PathVariable UUID invoiceId,
            @Valid @RequestBody(required = false) ConfirmInvoiceMatchRequest request) {
        return ResponseEntity.ok(invoiceService.confirmMatch(contractId, invoiceId, request));
    }

    @PostMapping("/{invoiceId}/match/reject")
    // A responsabile too, on the contracts assigned to them: they know that
    // supplier best. The service refuses anyone else's (checkManagerCanAccess).
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ElectronicInvoiceDTO> rejectMatch(
            @PathVariable UUID contractId,
            @PathVariable UUID invoiceId) {
        return ResponseEntity.ok(invoiceService.rejectMatch(contractId, invoiceId));
    }

    @PostMapping("/match/recompute")
    @PreAuthorize("hasRole('ADMIN')")
    @CostlyOperation(CostlyOperation.Cost.HEAVY)
    public ResponseEntity<List<ElectronicInvoiceDTO>> recomputeMatches(@PathVariable UUID contractId) {
        return ResponseEntity.ok(invoiceService.recomputeMatches(contractId));
    }
}
