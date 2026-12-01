/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.config;

import java.time.Duration;

import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import com.donatodev.bcm_backend.service.ContractTermsModel;
import com.donatodev.bcm_backend.service.OllamaContractTermsModel;

/**
 * The local model that reads contract renewal terms, only when the AI reading
 * is switched on ({@code bcm.ai.contract-terms.enabled=true}).
 * <p>
 * Its own HTTP client: a reading takes about a minute on the server's CPU,
 * past the two minutes every other outbound call is given
 * (spring.http.clients.read-timeout), so it gets its own limit. Like the
 * others it never follows a redirect (OWASP API7), and Ollama's URL is the
 * one OutboundDestinations already checked at startup.
 */
@Configuration
@ConditionalOnProperty(name = "bcm.ai.contract-terms.enabled", havingValue = "true")
public class ContractTermsModelConfig {

    @Bean
    public ContractTermsModel contractTermsModel(
            @Value("${spring.ai.ollama.base-url}") String ollamaUrl,
            @Value("${bcm.ai.contract-terms.model:qwen3:4b}") String model,
            @Value("${bcm.ai.contract-terms.timeout:PT5M}") String timeout,
            @Value("${bcm.ai.contract-terms.keep-alive:30m}") String keepAlive,
            OutboundDestinations outbound) {
        RestTemplateConfig.NoRedirectRequestFactory factory = new RestTemplateConfig.NoRedirectRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        factory.setReadTimeout((int) Duration.parse(timeout).toMillis());
        OllamaApi api = OllamaApi.builder()
                .baseUrl(ollamaUrl)
                .restClientBuilder(RestClient.builder().requestFactory(factory))
                .build();
        return new OllamaContractTermsModel(api, model, keepAlive);
    }
}
