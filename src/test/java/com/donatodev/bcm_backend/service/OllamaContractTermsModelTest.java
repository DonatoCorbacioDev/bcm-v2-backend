/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaApi.ChatRequest;
import org.springframework.ai.ollama.api.OllamaApi.ChatResponse;
import org.springframework.ai.ollama.api.OllamaApi.Message;
import org.springframework.ai.ollama.api.OllamaApi.Message.Role;
import org.springframework.web.client.ResourceAccessException;

import com.donatodev.bcm_backend.dto.ContractTermsDTO.Field;
import com.donatodev.bcm_backend.service.ContractTermsGuards.ModelAnswer;

/** The Ollama request as measured in the research, and how its answers and failures are read. No Ollama runs here. */
@DisplayName("OllamaContractTermsModel")
class OllamaContractTermsModelTest {

    private static final List<String> PASSAGES = List.of("testo");

    private final OllamaApi api = mock(OllamaApi.class);
    private final OllamaContractTermsModel model = new OllamaContractTermsModel(api, "qwen3:4b", "30m");

    private static ChatResponse answer(String content) {
        return new ChatResponse("qwen3:4b", null, Message.builder(Role.ASSISTANT).content(content).build(),
                "stop", true, null, null, null, null, null, null);
    }

    @Test
    @DisplayName("sends the research's request: instructions, invented example, schema, temperature 0, no long reasoning")
    void request() {
        ChatRequest request = model.request(List.of("Il contratto si rinnova tacitamente."));

        assertThat(request.model()).isEqualTo("qwen3:4b");
        assertThat(request.stream()).isFalse();
        assertThat(request.format()).isEqualTo(OllamaContractTermsModel.SCHEMA);
        assertThat(request.options()).containsEntry("temperature", 0).containsEntry("seed", 7).containsEntry("num_ctx", 8192);
        assertThat(request.keepAlive()).isEqualTo("30m");
        assertThat(request.think()).isNotNull();
        assertThat(request.messages()).extracting(Message::role)
                .containsExactly(Role.SYSTEM, Role.USER, Role.ASSISTANT, Role.USER);
        assertThat(request.messages().get(3).content()).isEqualTo("[pagina 1] Il contratto si rinnova tacitamente.");
        assertThat(request.messages().get(1).content()).doesNotContain("[FORNITORE]");
    }

    @Test
    @DisplayName("reads one answer per field, numbers and booleans as text")
    void readsAnswers() {
        when(api.chat(any())).thenReturn(answer("""
                {"AUTO_RENEW": {"status": "found", "value": true, "unit": null, "quote": "si rinnova tacitamente"},
                 "NOTICE_DAYS": {"status": "found", "value": 60, "unit": "giorni", "quote": "almeno 60 giorni prima"},
                 "END_DATE": {"status": "absent", "value": null, "unit": null, "quote": ""}}"""));

        Map<Field, ModelAnswer> answers = model.read(List.of("testo"));

        assertThat(answers).containsEntry(Field.AUTO_RENEW, new ModelAnswer("found", "true", null, "si rinnova tacitamente"));
        assertThat(answers.get(Field.NOTICE_DAYS).value()).isEqualTo("60");
        assertThat(answers.get(Field.END_DATE).status()).isEqualTo("absent");
        assertThat(answers).doesNotContainKey(Field.START_DATE);
    }

    @Test
    @DisplayName("an answer that is not the JSON asked for is a bad answer, never a guess")
    void badAnswer() {
        when(api.chat(any())).thenReturn(answer("Il preavviso è di 60 giorni."));
        assertThatThrownBy(() -> model.read(PASSAGES))
                .isInstanceOf(ContractTermsModelException.class).extracting("code").isEqualTo("bad_answer");

        when(api.chat(any())).thenReturn(answer(""));
        assertThatThrownBy(() -> model.read(PASSAGES))
                .isInstanceOf(ContractTermsModelException.class).extracting("code").isEqualTo("bad_answer");
        // Valid JSON, but a list or a bare value: not the object asked for.
        when(api.chat(any())).thenReturn(answer("[1, 2]"));
        assertThatThrownBy(() -> model.read(PASSAGES))
                .isInstanceOf(ContractTermsModelException.class).extracting("code").isEqualTo("bad_answer");
    }

    @Test
    @DisplayName("a model too slow is a timeout, a model down is unreachable")
    void failures() {
        doThrow(new ResourceAccessException("read", new SocketTimeoutException("Read timed out"))).when(api).chat(any());
        assertThatThrownBy(() -> model.read(List.of("testo"))).extracting("code").isEqualTo("timeout");

        doThrow(new ResourceAccessException("connect", new java.net.ConnectException("refused"))).when(api).chat(any());
        assertThatThrownBy(() -> model.read(List.of("testo"))).extracting("code").isEqualTo("unreachable");

        // An HTTP error from the model server (a 500, a model not pulled) is unreachable too.
        doThrow(new org.springframework.web.client.HttpServerErrorException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR))
                .when(api).chat(any());
        assertThatThrownBy(() -> model.read(List.of("testo"))).extracting("code").isEqualTo("unreachable");
    }

    @Test
    @DisplayName("the answer is read field by field: missing fields, non-object entries and JSON nulls are left out or empty")
    void parsesFieldByField() {
        Map<Field, ModelAnswer> answers = OllamaContractTermsModel.parse("""
                {"NOTICE_DAYS": {"status": "found", "value": "60", "unit": null},
                 "AUTO_RENEW": "true"}
                """);

        assertThat(answers).containsOnlyKeys(Field.NOTICE_DAYS);
        ModelAnswer notice = answers.get(Field.NOTICE_DAYS);
        assertThat(notice.value()).isEqualTo("60");
        assertThat(notice.unit()).isNull();
        assertThat(notice.quote()).isNull();
    }

    @Test
    @DisplayName("no answer at all is a bad answer")
    void nullAnswer() {
        assertThatThrownBy(() -> OllamaContractTermsModel.parse(null))
                .isInstanceOf(ContractTermsModelException.class).extracting("code").isEqualTo("bad_answer");
    }
}
