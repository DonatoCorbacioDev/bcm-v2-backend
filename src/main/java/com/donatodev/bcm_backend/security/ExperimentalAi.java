/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an AI endpoint the interface keeps hidden until its results are
 * reliable (forecast, risk scores, anomalies, the agent, clause risk, semantic
 * search). {@link ExperimentalAiGate} answers 404 to it unless
 * {@code bcm.ai.experimental.enabled=true}, so what the API offers matches
 * what /trasparenza-ai says is available.
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface ExperimentalAi {
}
