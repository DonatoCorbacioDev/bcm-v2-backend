/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.exception;

/** A feature switched off on this server: answered as 404, as if it were not there. */
public class FeatureNotAvailableException extends RuntimeException {

    public FeatureNotAvailableException() {
        super("Funzione non disponibile");
    }
}
