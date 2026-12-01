/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.support;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;

/** Waits on the system clock in tests. */
public final class Clocks {

    private Clocks() {
    }

    /**
     * Returns once the clock is in a later whole second than now: tokens carry
     * whole seconds, so what happens next falls after the tokens issued so far.
     */
    public static void waitForNextSecond() {
        long now = Instant.now().getEpochSecond();
        await().atMost(Duration.ofSeconds(3)).pollInterval(Duration.ofMillis(20))
                .until(() -> Instant.now().getEpochSecond() > now);
    }
}
