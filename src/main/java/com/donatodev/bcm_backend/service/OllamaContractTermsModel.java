/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaApi.ChatRequest;
import org.springframework.ai.ollama.api.OllamaApi.ChatResponse;
import org.springframework.ai.ollama.api.OllamaApi.Message;
import org.springframework.ai.ollama.api.OllamaApi.Message.Role;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import com.donatodev.bcm_backend.dto.ContractTermsDTO.Field;
import com.donatodev.bcm_backend.service.ContractTermsGuards.ModelAnswer;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The renewal terms read by a local model through Ollama (Spring AI's
 * OllamaApi), with the request measured in the research pipeline
 * (bcm-v2-ml/research/contract-terms/pipeline/llm.py): same instructions,
 * same invented example, same JSON schema, temperature 0, fixed seed, no long
 * reasoning. Only the selected passages are sent, to the Ollama of this
 * server: no contract text leaves it.
 * <p>
 * The API is called directly rather than through a ChatModel: one request,
 * no automatic retries (a reading takes a minute; a failed one is marked so
 * and asked again by the user).
 */
public class OllamaContractTermsModel implements ContractTermsModel {

    static final String SYSTEM = """
            Sei un assistente che legge condizioni generali di contratti italiani tra aziende.
            Per ogni campo rispondi con:
            - "found" solo se il testo lo dice chiaramente: "value", "unit" e "quote" (parole COPIATE IDENTICHE dal testo, al massimo 25 parole);
            - "absent" se il testo non lo dice (per esempio rimanda al frontespizio, al modulo d'ordine o lascia uno spazio vuoto);
            - "ambiguous" se il testo dà valori diversi per casi diversi o non si capisce quale vale.
            Non indovinare mai: un campo vuoto è meglio di un valore sbagliato.

            Campi:
            - AUTO_RENEW: il contratto si rinnova tacitamente o automaticamente alla scadenza? value true o false. Un contratto "a tempo indeterminato" fin dall'inizio non si rinnova: false.
            - NOTICE_DAYS: il preavviso per la DISDETTA, cioè per non far rinnovare il contratto alla scadenza. value numero, unit "giorni" o "mesi" come scritto (non convertire). Non è il preavviso di recesso anticipato, né quello per cambiare i prezzi.
            - RENEWAL_MONTHS: la durata di ogni rinnovo. value numero, unit "mesi" o "anni" come scritto ("di anno in anno" = 1 anni). Se si rinnova "a tempo indeterminato": absent.
            - START_DATE e END_DATE: solo date di calendario scritte nel testo, in formato AAAA-MM-GG. "Dalla firma" o "dall'attivazione" non sono date: absent.
            Per gli assenti: value null, unit null, quote "".
            Rispondi solo con il JSON.""";

    static final String EXAMPLE_TEXT = "[pagina 2] Art. 4 Durata. Il contratto ha durata di ventiquattro mesi dalla data di "
            + "attivazione e si rinnova tacitamente per periodi di dodici mesi, salvo disdetta da inviarsi a mezzo PEC almeno "
            + "45 giorni prima della scadenza. Il Fornitore può modificare i prezzi con preavviso di 60 giorni. Il Cliente può "
            + "recedere in ogni momento con preavviso di 30 giorni.";

    static final String EXAMPLE_ANSWER = "{\"AUTO_RENEW\": {\"status\": \"found\", \"value\": true, \"unit\": null, "
            + "\"quote\": \"si rinnova tacitamente per periodi di dodici mesi\"}, \"NOTICE_DAYS\": {\"status\": \"found\", "
            + "\"value\": 45, \"unit\": \"giorni\", \"quote\": \"almeno 45 giorni prima della scadenza\"}, \"RENEWAL_MONTHS\": "
            + "{\"status\": \"found\", \"value\": 12, \"unit\": \"mesi\", \"quote\": \"per periodi di dodici mesi\"}, "
            + "\"START_DATE\": {\"status\": \"absent\", \"value\": null, \"unit\": null, \"quote\": \"\"}, \"END_DATE\": "
            + "{\"status\": \"absent\", \"value\": null, \"unit\": null, \"quote\": \"\"}}";

    private static final ObjectMapper JSON = new ObjectMapper();
    // The answer's keys and JSON types, named once for the schema and the parsing.
    private static final String STATUS = "status";
    private static final String VALUE = "value";
    private static final String UNIT = "unit";
    private static final String QUOTE = "quote";
    private static final String TYPE = "type";
    private static final String STRING = "string";
    static final Map<String, Object> SCHEMA = schema();

    private final OllamaApi api;
    private final String model;
    private final String keepAlive;

    public OllamaContractTermsModel(OllamaApi api, String model, String keepAlive) {
        this.api = api;
        this.model = model;
        this.keepAlive = keepAlive;
    }

    @Override
    public String name() {
        return model;
    }

    @Override
    public Map<Field, ModelAnswer> read(List<String> passages) {
        ChatResponse response;
        try {
            response = api.chat(request(passages));
        } catch (ResourceAccessException e) {
            throw new ContractTermsModelException(isTimeout(e) ? "timeout" : "unreachable", e);
        } catch (RestClientException e) {
            throw new ContractTermsModelException("unreachable", e);
        }
        // An empty reply (no message) is a bad answer, like one that is not JSON.
        String content = java.util.Optional.ofNullable(response).map(ChatResponse::message).map(Message::content)
                .orElse(null);
        return parse(content);
    }

    ChatRequest request(List<String> passages) {
        String text = passages.stream().map(p -> "[pagina 1] " + p).collect(Collectors.joining("\n\n"));
        return ChatRequest.builder(model)
                .messages(List.of(
                        Message.builder(Role.SYSTEM).content(SYSTEM).build(),
                        Message.builder(Role.USER).content(EXAMPLE_TEXT).build(),
                        Message.builder(Role.ASSISTANT).content(EXAMPLE_ANSWER).build(),
                        Message.builder(Role.USER).content(text).build()))
                .stream(false)
                .format(SCHEMA)
                .disableThinking()
                .keepAlive(keepAlive)
                .options(Map.of("temperature", 0, "num_ctx", 8192, "seed", 7))
                .build();
    }

    /** The model's JSON as one answer per field; anything else is a bad answer, never a guess. */
    static Map<Field, ModelAnswer> parse(String content) {
        if (content == null || content.isBlank()) {
            throw new ContractTermsModelException("bad_answer", null);
        }
        JsonNode root;
        try {
            root = JSON.readTree(content);
        } catch (JacksonException e) {
            throw new ContractTermsModelException("bad_answer", e);
        }
        // Never null: the text is not blank, so Jackson always gives a node.
        if (!root.isObject()) {
            throw new ContractTermsModelException("bad_answer", null);
        }
        Map<Field, ModelAnswer> answers = new EnumMap<>(Field.class);
        for (Field field : Field.values()) {
            JsonNode node = root.get(field.name());
            if (node != null && node.isObject()) {
                answers.put(field, new ModelAnswer(text(node.get(STATUS)), text(node.get(VALUE)),
                        text(node.get(UNIT)), text(node.get(QUOTE))));
            }
        }
        return answers;
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    private static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> schema() {
        Map<String, Object> field = Map.of(
                TYPE, "object",
                "properties", Map.of(
                        STATUS, Map.of(TYPE, STRING, "enum", List.of("found", "absent", "ambiguous")),
                        VALUE, Map.of(TYPE, List.of(STRING, "number", "boolean", "null")),
                        UNIT, Map.of(TYPE, List.of(STRING, "null"),
                                "enum", java.util.Arrays.asList("giorni", "mesi", "anni", null)),
                        QUOTE, Map.of(TYPE, STRING)),
                "required", List.of(STATUS, VALUE, UNIT, QUOTE));
        Map<String, Object> properties = new java.util.LinkedHashMap<>();
        for (Field f : Field.values()) {
            properties.put(f.name(), field);
        }
        return Map.of(TYPE, "object", "properties", properties,
                "required", java.util.Arrays.stream(Field.values()).map(Field::name).toList());
    }
}
