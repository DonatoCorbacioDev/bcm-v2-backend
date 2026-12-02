/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.exception;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("StaleDataException: a change from an out-of-date copy is refused")
class StaleDataExceptionTest {

    @Test
    @DisplayName("the version read and the current one agree: the change goes ahead")
    void sameVersion() {
        assertThatCode(() -> StaleDataException.check(4L, 4)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a client that sends no version is let through: JPA still catches overlapping writes")
    void noVersionSent() {
        assertThatCode(() -> StaleDataException.check(null, 4)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("someone changed it meanwhile: refused, with the message the user reads")
    void changedMeanwhile() {
        assertThatThrownBy(() -> StaleDataException.check(3L, 4))
                .isInstanceOf(StaleDataException.class)
                .hasMessage(StaleDataException.MESSAGE);
    }
}
