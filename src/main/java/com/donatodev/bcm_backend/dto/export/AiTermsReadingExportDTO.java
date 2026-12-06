/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto.export;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * One element of {@code data/ai_terms_readings.json}: a reading of renewal,
 * notice and dates the language model made on a document. Its values were
 * proposals: they became contract data only where a user confirmed them in
 * the form, which contract_history and audit_logs record (who, when).
 */
public record AiTermsReadingExportDTO(
        UUID id,
        UUID documentId,
        String origin,
        String model,
        String status,
        JsonNode result,
        Instant requestedAt,
        Instant finishedAt) {

    /** Says in the file what every row is, for whoever reads it outside BCM. */
    public static final String AI_PROPOSAL_ORIGIN = "Proposto dall'AI (regole fisse e modello concordi), da confermare";
}
