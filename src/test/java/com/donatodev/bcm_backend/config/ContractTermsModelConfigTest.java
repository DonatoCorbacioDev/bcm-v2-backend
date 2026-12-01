/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.donatodev.bcm_backend.service.ContractTermsModel;

@DisplayName("ContractTermsModelConfig: the local model exists only when the AI reading is switched on")
class ContractTermsModelConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ContractTermsModelConfig.class)
            .withBean(OutboundDestinations.class, "localhost", "http://localhost:8000", "http://localhost:11434")
            .withPropertyValues("spring.ai.ollama.base-url=http://localhost:11434");

    @Test
    @DisplayName("off (the default): no model, so BCM reads terms with the rules alone")
    void offByDefault() {
        runner.run(context -> assertThat(context).doesNotHaveBean(ContractTermsModel.class));
    }

    @Test
    @DisplayName("on: the configured model, named as in each reading's record")
    void on() {
        runner.withPropertyValues("bcm.ai.contract-terms.enabled=true", "bcm.ai.contract-terms.model=qwen3:4b")
                .run(context -> assertThat(context.getBean(ContractTermsModel.class).name()).isEqualTo("qwen3:4b"));
        assertThat(Duration.parse("PT5M")).isGreaterThan(Duration.ofMinutes(2));
    }
}
