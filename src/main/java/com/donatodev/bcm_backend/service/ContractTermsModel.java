/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.List;
import java.util.Map;

import com.donatodev.bcm_backend.dto.ContractTermsDTO.Field;
import com.donatodev.bcm_backend.service.ContractTermsGuards.ModelAnswer;

/**
 * A local language model that reads the renewal terms from a contract's
 * passages. Its answers are never shown as they are: ContractTermsGuards
 * checks each against the text and the rules first.
 */
public interface ContractTermsModel {

    /** The model's name, kept with each reading ("qwen3:4b"). */
    String name();

    /**
     * One answer per field it gives; a field it leaves out counts as absent.
     *
     * @throws ContractTermsModelException when the model cannot be reached or does not answer in time
     */
    Map<Field, ModelAnswer> read(List<String> passages);

    /** The model could not give an answer: the reading is marked failed, never retried in a loop. */
    class ContractTermsModelException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;

        public ContractTermsModelException(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }

        /** A short code for the record ("timeout", "unreachable", "bad_answer"), never contract text. */
        public String code() {
            return code;
        }
    }
}
