/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.exception;

/**
 * No OCR slot came free in time: the scan was not read. Never stored as an
 * empty text, so the next request that needs the text tries again.
 */
public class OcrBusyException extends RuntimeException {

    public OcrBusyException() {
        super("Lettura del documento occupata: riprova tra qualche minuto");
    }
}
