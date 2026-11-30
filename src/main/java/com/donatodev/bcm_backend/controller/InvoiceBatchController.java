/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.controller;

import java.io.IOException;
import java.util.List;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.dto.InvoiceBatchItemDTO;
import com.donatodev.bcm_backend.security.CostlyOperation;
import com.donatodev.bcm_backend.service.InvoiceBatchService;

/** Many supplier invoices at once, each put in its contract. */
@RestController
@RequestMapping("/invoices")
public class InvoiceBatchController {

    private final InvoiceBatchService invoiceBatchService;

    public InvoiceBatchController(InvoiceBatchService invoiceBatchService) {
        this.invoiceBatchService = invoiceBatchService;
    }

    /**
     * The month's invoices (.xml, .p7m, or the Cassetto fiscale's .zip): a
     * report line per invoice. A responsabile places them only in the
     * contracts assigned to them.
     */
    @PostMapping(value = "/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @CostlyOperation(CostlyOperation.Cost.HEAVY)
    public ResponseEntity<List<InvoiceBatchItemDTO>> upload(@RequestParam("files") List<MultipartFile> files)
            throws IOException {
        return ResponseEntity.ok(invoiceBatchService.upload(files));
    }
}
