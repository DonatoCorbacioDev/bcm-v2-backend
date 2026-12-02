/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.donatodev.bcm_backend.dto.ContractTermsDTO;
import com.donatodev.bcm_backend.dto.ContractTermsDTO.AiStatus;
import com.donatodev.bcm_backend.dto.ContractTermsDTO.Field;
import com.donatodev.bcm_backend.dto.ContractTermsDTO.Term;
import com.donatodev.bcm_backend.entity.ContractDocument;
import com.donatodev.bcm_backend.entity.ContractTermsAnalysis;
import com.donatodev.bcm_backend.entity.ContractTermsAnalysis.Status;
import com.donatodev.bcm_backend.exception.TooManyRequestsException;
import com.donatodev.bcm_backend.repository.ContractDocumentRepository;
import com.donatodev.bcm_backend.repository.ContractTermsAnalysisRepository;
import com.donatodev.bcm_backend.security.PublicDemoGuard;
import com.donatodev.bcm_backend.service.ContractTermsGuards.ModelAnswer;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * The local-model reading of renewal terms: asked for by a user, queued, run
 * one at a time (a reading takes about a minute on the server's CPU, two at
 * once would slow everything else), and combined with the rules by
 * ContractTermsGuards when the terms are read.
 * <p>
 * Off unless {@code bcm.ai.contract-terms.enabled=true}: then BCM reads terms
 * with the rules alone, as it always did. The public demo account never
 * starts a reading: it sees the examples read at night by the demo's
 * internal admin (demo-reset.sh), and nothing for a PDF of its own.
 */
@Service
public class ContractTermsAnalysisService {

    private static final Logger logger = LoggerFactory.getLogger(ContractTermsAnalysisService.class);
    private static final TypeReference<Map<Field, ModelAnswer>> ANSWERS = new TypeReference<>() { };
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Readings one organization may have waiting or running at once. */
    static final int MAX_WAITING_PER_ORG = 10;
    private static final List<Status> WAITING = List.of(Status.PENDING, Status.RUNNING);

    private final boolean enabled;
    private final Duration stuckAfter;
    private final ContractTermsAnalysisRepository repository;
    private final ContractDocumentRepository documentRepository;
    private final ObjectProvider<ContractTermsModel> model;
    private final PublicDemoGuard demoGuard;
    private final TransactionTemplate transactions;
    private final Clock clock;

    @Autowired
    public ContractTermsAnalysisService(
            @Value("${bcm.ai.contract-terms.enabled:false}") boolean enabled,
            @Value("${bcm.ai.contract-terms.stuck-after:PT15M}") Duration stuckAfter,
            ContractTermsAnalysisRepository repository,
            ContractDocumentRepository documentRepository,
            ObjectProvider<ContractTermsModel> model,
            PublicDemoGuard demoGuard,
            PlatformTransactionManager transactionManager) {
        this(enabled, stuckAfter, repository, documentRepository, model, demoGuard,
                new TransactionTemplate(transactionManager), Clock.systemUTC());
    }

    ContractTermsAnalysisService(boolean enabled, Duration stuckAfter,
            ContractTermsAnalysisRepository repository,
            ContractDocumentRepository documentRepository,
            ObjectProvider<ContractTermsModel> model,
            PublicDemoGuard demoGuard,
            TransactionTemplate transactions,
            Clock clock) {
        this.enabled = enabled;
        this.stuckAfter = stuckAfter;
        this.repository = repository;
        this.documentRepository = documentRepository;
        this.model = model;
        this.demoGuard = demoGuard;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Whether the AI reading is switched on, with a model configured. */
    private boolean switchedOn() {
        return enabled && model.getIfAvailable() != null;
    }

    /** The public demo account: it sees the readings already done (the nightly examples), never starts one. */
    private boolean publicDemo() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && demoGuard.isPublicDemo(auth.getName());
    }

    /** Whether the current user may start an AI reading: switched on, not the public demo. */
    public boolean enabledForCurrentUser() {
        return switchedOn() && !publicDemo();
    }

    /**
     * The terms of a document's text as the user sees them. Off: the rules'
     * terms, as always. On: the clauses to check, and only the terms the rules
     * and the model agree on, once the model has read this very text.
     */
    public ContractTermsDTO view(UUID orgId, UUID documentId, String text, List<Term> rulesTerms) {
        if (!switchedOn()) {
            return new ContractTermsDTO(documentId, rulesTerms);
        }
        List<String> clauses = ContractTermsPassages.clauses(text);
        Optional<ContractTermsAnalysis> analysis =
                repository.findByOrgIdAndDocumentIdAndTextSha256(orgId, documentId, sha256(text));
        if (analysis.isEmpty()) {
            // The public demo shows the nightly examples only: a visitor's own PDF is never read by the model.
            return new ContractTermsDTO(documentId, List.of(), clauses,
                    publicDemo() ? AiStatus.EXAMPLES_ONLY : AiStatus.NOT_REQUESTED);
        }
        ContractTermsAnalysis a = analysis.get();
        return switch (a.getStatus()) {
            case PENDING -> new ContractTermsDTO(documentId, List.of(), clauses, AiStatus.PENDING);
            case RUNNING -> new ContractTermsDTO(documentId, List.of(), clauses, AiStatus.RUNNING);
            case FAILED -> new ContractTermsDTO(documentId, List.of(), clauses, AiStatus.UNAVAILABLE);
            case DONE -> new ContractTermsDTO(documentId,
                    ContractTermsGuards.agreement(rulesTerms, answers(a.getResultJson()), text),
                    clauses, AiStatus.DONE);
        };
    }

    /**
     * Queues the reading of this text of the document, once: asking again for
     * the same text gives back the reading already queued or done. A failed
     * reading is queued again (the model may be back).
     */
    public void request(UUID orgId, UUID documentId, String text) {
        if (!enabledForCurrentUser()) {
            return;
        }
        String hash = sha256(text);
        Optional<ContractTermsAnalysis> existing = repository.findByOrgIdAndDocumentIdAndTextSha256(orgId, documentId, hash);
        if (existing.isPresent()) {
            ContractTermsAnalysis a = existing.get();
            if (a.getStatus() == Status.FAILED) {
                requireRoomInQueue(orgId);
                a.setStatus(Status.PENDING);
                a.setErrorCode(null);
                a.setRequestedAt(clock.instant());
                a.setStartedAt(null);
                a.setFinishedAt(null);
                repository.save(a);
            }
            return;
        }
        requireRoomInQueue(orgId);
        repository.save(ContractTermsAnalysis.builder()
                .orgId(orgId)
                .documentId(documentId)
                .textSha256(hash)
                .status(Status.PENDING)
                .model(model.getObject().name())
                .requestedAt(clock.instant())
                .build());
    }

    /**
     * One queue serves every organization, a reading takes about a minute:
     * an organization with this many readings waiting or running asks for
     * more once they are done, so no one waits hours behind another's archive.
     */
    private void requireRoomInQueue(UUID orgId) {
        long waiting = repository.countByOrgIdAndStatusIn(orgId, WAITING);
        if (waiting >= MAX_WAITING_PER_ORG) {
            throw new TooManyRequestsException("Ci sono già " + waiting
                    + " documenti in lettura con l'AI: chiedi gli altri quando avranno finito");
        }
    }

    /**
     * The queue's worker: gives up readings stuck past the limit, then reads
     * the oldest waiting one. The model call runs outside any transaction (it
     * takes a minute); only the claim and the result are written.
     */
    @Scheduled(fixedDelayString = "${bcm.ai.contract-terms.poll-ms:10000}")
    public void processNext() {
        if (!enabled || model.getIfAvailable() == null) {
            return;
        }
        Instant now = clock.instant();
        transactions.executeWithoutResult(status -> giveUpStuck(now));
        Optional<ContractTermsAnalysis> next = repository.findFirstByStatusOrderByRequestedAtAsc(Status.PENDING);
        if (next.isEmpty()) {
            return;
        }
        UUID id = next.get().getId();
        Integer claimed = transactions.execute(status -> repository.claim(id, now));
        // One row taken: this worker reads it. None (another one took it first): leave it.
        if (!Integer.valueOf(1).equals(claimed)) {
            return;
        }
        String text = documentRepository.findById(next.get().getDocumentId())
                .map(ContractDocument::getExtractedText).orElse(null);
        if (text == null || !sha256(text).equals(next.get().getTextSha256())) {
            finish(id, Status.FAILED, null, "text_changed");
            return;
        }
        try {
            Map<Field, ModelAnswer> answers = model.getObject().read(ContractTermsPassages.select(text));
            finish(id, Status.DONE, JSON.writeValueAsString(checkedOnly(answers, text)), null);
        } catch (ContractTermsModelException e) {
            logger.warn("Contract terms reading {} failed: {}",
                    String.valueOf(id).replaceAll("[\r\n]", "_"), e.code().replaceAll("[\r\n]", "_"));
            finish(id, Status.FAILED, null, e.code());
        }
    }

    /** Only the answers that pass the checks are kept: no unverified model output is stored. */
    private static Map<Field, ModelAnswer> checkedOnly(Map<Field, ModelAnswer> answers, String text) {
        Map<Field, ModelAnswer> kept = new EnumMap<>(Field.class);
        answers.forEach((field, answer) -> {
            if (ContractTermsGuards.checkedModelValue(field, answer, text) != null) {
                kept.put(field, answer);
            }
        });
        return kept;
    }

    private void giveUpStuck(Instant now) {
        for (ContractTermsAnalysis a : repository.findByStatusAndStartedAtBefore(Status.RUNNING, now.minus(stuckAfter))) {
            a.setStatus(Status.FAILED);
            a.setErrorCode("stuck");
            a.setFinishedAt(now);
        }
    }

    private void finish(UUID id, Status status, String resultJson, String errorCode) {
        transactions.executeWithoutResult(tx -> repository.findById(id).ifPresent(a -> {
            a.setStatus(status);
            a.setResultJson(resultJson);
            a.setErrorCode(errorCode);
            a.setFinishedAt(clock.instant());
        }));
    }

    private static Map<Field, ModelAnswer> answers(String json) {
        return json == null ? Map.of() : JSON.readValue(json, ANSWERS);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
