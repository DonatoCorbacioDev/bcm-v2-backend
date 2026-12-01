/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

/**
 * The local model could not give an answer (ContractTermsModel): the reading
 * is marked failed, never retried in a loop.
 */
public class ContractTermsModelException extends RuntimeException {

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
