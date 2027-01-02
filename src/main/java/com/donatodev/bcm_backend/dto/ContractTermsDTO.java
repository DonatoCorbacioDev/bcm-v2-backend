/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto;

import java.util.UUID;
import java.util.List;

/**
 * Contract terms read from a document's text, each with the sentence it comes
 * from so a person can check it before using it.
 * <p>
 * With the AI reading switched off (the default) the terms are the fixed
 * rules' alone, as they always were. With it on, a term is proposed only
 * where the rules and the local model agree (ContractTermsGuards); until the
 * model has read the document, or when it cannot, no term is proposed and
 * the clauses are there to read.
 *
 * @param documentId the document the text was read from
 * @param terms      the terms found; a term the text doesn't state, or
 *                   states in contradictory ways, is simply absent
 * @param clauses    with the AI reading on, the sentences about duration,
 *                   renewal and notice for the user to check; empty otherwise
 * @param aiStatus   where the AI reading of this text stands
 */
public record ContractTermsDTO(UUID documentId, List<Term> terms, List<String> clauses, AiStatus aiStatus) {

    /** The rules' terms alone, as without the AI reading. */
    public ContractTermsDTO(UUID documentId, List<Term> terms) {
        this(documentId, terms, List.of(), AiStatus.DISABLED);
    }

    /**
     * DISABLED: switched off; NOT_REQUESTED: on, not asked for this text yet;
     * PENDING and RUNNING: queued or reading; DONE: terms are the agreed ones;
     * UNAVAILABLE: the model could not read it (only the clauses are given);
     * EXAMPLES_ONLY: the public demo, on a document that is not one of its
     * examples read at night (only the clauses are given).
     */
    public enum AiStatus { DISABLED, NOT_REQUESTED, PENDING, RUNNING, DONE, UNAVAILABLE, EXAMPLES_ONLY }

    /** Which contract field a term fills. */
    public enum Field { AUTO_RENEW, NOTICE_DAYS, RENEWAL_MONTHS, START_DATE, END_DATE }

    /**
     * @param field     the contract field
     * @param value     machine value: "true"/"false", a number of days or
     *                  months, or an ISO date (yyyy-MM-dd)
     * @param asWritten how the text says it. For the notice always "N giorni",
     *                  "N mesi" or "1 mese" (ContractTermsExtractor.noticeAsWritten):
     *                  the frontend saves a notice in months as months, since
     *                  value holds it in days (30 a month) only to compare the
     *                  rules with the model
     * @param sentence  the sentence the value was read from
     */
    public record Term(Field field, String value, String asWritten, String sentence) {
    }
}
