/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.donatodev.bcm_backend.dto.ContractTermsDTO.Term;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes what the rule-based {@link ContractTermsExtractor} proposes for every
 * case of the hand-written corpus, so the research notebooks
 * (bcm-v2-ml/research/contract-terms) can compare it, case by case, with
 * local language models. Test code only: it reads the extractor as it is and
 * changes nothing in it.
 * <p>
 * Skipped unless asked for, so a normal build never writes a file:
 * {@code mvn test -Dtest=ContractTermsPredictionsExport -Dcontract.terms.export=<file.json>}.
 * The file records the SHA-256 of the corpus and of the extractor's source,
 * so a result is always tied to the exact rules and cases it came from.
 */
@DisplayName("ContractTermsExtractor predictions export (on demand only)")
class ContractTermsPredictionsExport {

    private static final String PROPERTY = "contract.terms.export";
    private static final List<String> SPLITS = List.of("dev", "dev2", "holdout", "holdout3");
    private static final Path EXTRACTOR_SOURCE =
            Path.of("src/main/java/com/donatodev/bcm_backend/service/ContractTermsExtractor.java");

    @Test
    @DisplayName("writes the rules' proposals for every corpus case, with timings and fingerprints")
    void export() throws IOException {
        String target = System.getProperty(PROPERTY);
        assumeTrue(target != null && !target.isBlank(), "set -D" + PROPERTY + "=<file.json> to export");

        byte[] corpusBytes;
        try (InputStream in = getClass().getResourceAsStream("/contract-terms/corpus.json")) {
            corpusBytes = in.readAllBytes();
        }
        ObjectMapper mapper = new ObjectMapper();
        JsonNode corpus = mapper.readTree(corpusBytes);
        ContractTermsExtractor extractor = new ContractTermsExtractor();

        ObjectNode out = mapper.createObjectNode();
        ObjectNode meta = out.putObject("meta");
        meta.put("generatedAt", Instant.now().toString());
        meta.put("corpusSha256", sha256(corpusBytes));
        meta.put("extractorSourceSha256", sha256(Files.readAllBytes(EXTRACTOR_SOURCE)));
        meta.put("note", "Rule-based ContractTermsExtractor, unchanged; values as the extractor returns them.");

        ArrayNode cases = out.putArray("cases");
        for (String split : SPLITS) {
            for (JsonNode item : corpus.get(split)) {
                String text = item.get("text").asString();
                long start = System.nanoTime();
                List<Term> terms = extractor.extract(text);
                long micros = (System.nanoTime() - start) / 1_000;

                ObjectNode row = cases.addObject();
                row.put("id", item.get("id").asString());
                row.put("split", split);
                row.put("elapsedMicros", micros);
                ArrayNode proposed = row.putArray("proposed");
                for (Term term : terms) {
                    ObjectNode t = proposed.addObject();
                    t.put("field", term.field().name());
                    t.put("value", term.value());
                    t.put("asWritten", term.asWritten());
                    t.put("sentence", term.sentence());
                }
            }
        }
        Path file = Path.of(target);
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(out), StandardCharsets.UTF_8);
    }

    /**
     * The same, on whole documents: every {@code <id>.json} of a folder (a JSON
     * array of page texts, as the research notebooks write them) is read as
     * one text, pages joined by a line break. The documents stay where they
     * are (the research keeps them off Git); only the output file is written:
     * {@code mvn test -Dtest=ContractTermsPredictionsExport
     * -Dcontract.terms.documents=<folder> -Dcontract.terms.export.documents=<file.json>}.
     */
    @Test
    @DisplayName("writes the rules' proposals for every document of a folder, on demand only")
    void exportDocuments() throws IOException {
        String folder = System.getProperty("contract.terms.documents");
        String target = System.getProperty("contract.terms.export.documents");
        assumeTrue(folder != null && !folder.isBlank() && target != null && !target.isBlank(),
                "set -Dcontract.terms.documents=<folder> and -Dcontract.terms.export.documents=<file.json> to export");

        ObjectMapper mapper = new ObjectMapper();
        ContractTermsExtractor extractor = new ContractTermsExtractor();
        ObjectNode out = mapper.createObjectNode();
        ObjectNode meta = out.putObject("meta");
        meta.put("generatedAt", Instant.now().toString());
        meta.put("extractorSourceSha256", sha256(Files.readAllBytes(EXTRACTOR_SOURCE)));
        meta.put("note", "Rule-based ContractTermsExtractor, unchanged; pages joined by a line break.");

        ArrayNode cases = out.putArray("cases");
        List<Path> documents;
        try (var files = Files.list(Path.of(folder))) {
            documents = files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
        }
        for (Path document : documents) {
            JsonNode pages = mapper.readTree(Files.readAllBytes(document));
            StringBuilder text = new StringBuilder();
            for (JsonNode page : pages) {
                text.append(page.asString()).append('\n');
            }
            long start = System.nanoTime();
            List<Term> terms = extractor.extract(text.toString());
            long micros = (System.nanoTime() - start) / 1_000;

            ObjectNode row = cases.addObject();
            row.put("id", document.getFileName().toString().replaceFirst("\\.json$", ""));
            row.put("split", "document");
            row.put("elapsedMicros", micros);
            ArrayNode proposed = row.putArray("proposed");
            for (Term term : terms) {
                ObjectNode t = proposed.addObject();
                t.put("field", term.field().name());
                t.put("value", term.value());
                t.put("asWritten", term.asWritten());
                t.put("sentence", term.sentence());
            }
        }
        Path file = Path.of(target);
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(out), StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
