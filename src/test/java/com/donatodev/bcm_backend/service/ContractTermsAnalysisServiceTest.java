/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.mockito.Mockito.mockStatic;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.mockito.MockedStatic;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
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

/** The AI reading's switch, queue and worker, with a fake model (no Ollama in tests). */
@DisplayName("ContractTermsAnalysisService")
class ContractTermsAnalysisServiceTest {

    private static final UUID ORG = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID DOC = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final Instant NOW = Instant.parse("2026-12-01T09:00:00Z");
    private static final String TEXT = "Art. 3 Durata. Il contratto ha durata di dodici mesi e si rinnova tacitamente per "
            + "periodi successivi di dodici mesi, salvo disdetta da inviarsi almeno 60 (sessanta) giorni prima della scadenza.";

    private final ContractTermsAnalysisRepository repository = mock(ContractTermsAnalysisRepository.class);
    private final ContractDocumentRepository documents = mock(ContractDocumentRepository.class);
    private final ContractTermsModel model = mock(ContractTermsModel.class);
    private final PublicDemoGuard demoGuard = new PublicDemoGuard("demo", "", null);
    private final TransactionTemplate transactions = new TransactionTemplate(mock(PlatformTransactionManager.class));

    @SuppressWarnings("unchecked")
    private final ObjectProvider<ContractTermsModel> provider = mock(ObjectProvider.class);

    private ContractTermsAnalysisService service(boolean enabled) {
        return new ContractTermsAnalysisService(enabled, Duration.ofMinutes(15), repository, documents, provider,
                demoGuard, transactions, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static List<Term> rules() {
        return new ContractTermsExtractor().extract(TEXT);
    }

    private static ModelAnswer found(String value, String unit, String quote) {
        return new ModelAnswer("found", value, unit, quote);
    }

    private static ContractTermsAnalysis analysis(Status status) {
        return ContractTermsAnalysis.builder().id(UUID.randomUUID()).orgId(ORG).documentId(DOC)
                .textSha256(ContractTermsAnalysisService.sha256(TEXT)).status(status).model("qwen3:4b")
                .requestedAt(NOW).build();
    }

    @BeforeEach
    void signIn() {
        when(provider.getIfAvailable()).thenReturn(model);
        when(provider.getObject()).thenReturn(model);
        when(model.name()).thenReturn("qwen3:4b");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("anna", null, List.of()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Nested
    @DisplayName("Switched off")
    class Off {

        @Test
        @DisplayName("terms are the rules' alone, as always, and nothing is queued or read")
        void rulesAsAlways() {
            ContractTermsDTO view = service(false).view(ORG, DOC, TEXT, rules());

            assertThat(view.aiStatus()).isEqualTo(AiStatus.DISABLED);
            assertThat(view.terms()).isEqualTo(rules());
            assertThat(view.clauses()).isEmpty();
            service(false).request(ORG, DOC, TEXT);
            service(false).processNext();
            verifyNoInteractions(repository, model);
        }

        @Test
        @DisplayName("the public demo never starts a reading: it sees the nightly examples, and only clauses elsewhere")
        void publicDemo() {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("demo", null, List.of()));
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.empty());

            ContractTermsDTO ownPdf = service(true).view(ORG, DOC, TEXT, rules());
            assertThat(ownPdf.aiStatus()).isEqualTo(AiStatus.EXAMPLES_ONLY);
            assertThat(ownPdf.terms()).isEmpty();
            assertThat(ownPdf.clauses()).isNotEmpty();
            service(true).request(ORG, DOC, TEXT);
            verify(repository, never()).save(any());

            ContractTermsAnalysis example = analysis(Status.DONE);
            example.setResultJson("{\"NOTICE_DAYS\":{\"status\":\"found\",\"value\":\"60\",\"unit\":\"giorni\","
                    + "\"quote\":\"almeno 60 (sessanta) giorni prima della scadenza\"}}");
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.of(example));
            ContractTermsDTO nightly = service(true).view(ORG, DOC, TEXT, rules());
            assertThat(nightly.aiStatus()).isEqualTo(AiStatus.DONE);
            assertThat(nightly.terms()).extracting(Term::field).containsExactly(Field.NOTICE_DAYS);
        }
    }

    @Nested
    @DisplayName("Switched on")
    class On {

        @Test
        @DisplayName("before a reading: the clauses to check and no terms (none is proposed without agreement)")
        void notRequested() {
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.empty());

            ContractTermsDTO view = service(true).view(ORG, DOC, TEXT, rules());

            assertThat(view.aiStatus()).isEqualTo(AiStatus.NOT_REQUESTED);
            assertThat(view.terms()).isEmpty();
            assertThat(view.clauses()).singleElement().asString().contains("rinnova tacitamente");
        }

        @Test
        @DisplayName("while queued or being read: its status, the clauses, and still no terms")
        void queuedAndRunning() {
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString()))
                    .thenReturn(Optional.of(analysis(Status.PENDING)), Optional.of(analysis(Status.RUNNING)));

            ContractTermsDTO queued = service(true).view(ORG, DOC, TEXT, rules());
            ContractTermsDTO running = service(true).view(ORG, DOC, TEXT, rules());

            assertThat(queued.aiStatus()).isEqualTo(AiStatus.PENDING);
            assertThat(running.aiStatus()).isEqualTo(AiStatus.RUNNING);
            assertThat(queued.terms()).isEmpty();
            assertThat(running.terms()).isEmpty();
            assertThat(running.clauses()).isNotEmpty();
        }

        @Test
        @DisplayName("a request queues the text once; a failed reading is queued again")
        void requestQueuesOnce() {
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.empty());
            service(true).request(ORG, DOC, TEXT);
            ArgumentCaptor<ContractTermsAnalysis> saved = ArgumentCaptor.forClass(ContractTermsAnalysis.class);
            verify(repository).save(saved.capture());
            assertThat(saved.getValue().getStatus()).isEqualTo(Status.PENDING);
            assertThat(saved.getValue().getTextSha256()).hasSize(64);

            ContractTermsAnalysis failed = analysis(Status.FAILED);
            failed.setErrorCode("timeout");
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.of(failed));
            service(true).request(ORG, DOC, TEXT);
            assertThat(failed.getStatus()).isEqualTo(Status.PENDING);
            assertThat(failed.getErrorCode()).isNull();
        }

        @Test
        @DisplayName("an organization with its share of the queue taken waits: no new reading, no failed one queued again")
        void queueShareTaken() {
            when(repository.countByOrgIdAndStatusIn(ORG, List.of(Status.PENDING, Status.RUNNING)))
                    .thenReturn((long) ContractTermsAnalysisService.MAX_WAITING_PER_ORG);
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.empty());
            ContractTermsAnalysisService service = service(true);

            assertThatThrownBy(() -> service.request(ORG, DOC, TEXT))
                    .isInstanceOf(TooManyRequestsException.class)
                    .hasMessage("Ci sono già 10 documenti in lettura con l'AI: chiedi gli altri quando avranno finito");

            ContractTermsAnalysis failed = analysis(Status.FAILED);
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.of(failed));
            assertThatThrownBy(() -> service.request(ORG, DOC, TEXT)).isInstanceOf(TooManyRequestsException.class);
            assertThat(failed.getStatus()).isEqualTo(Status.FAILED);
            verify(repository, never()).save(any());
        }

        @Test
        @DisplayName("the worker reads the oldest waiting text and keeps only checked answers")
        void workerReads() {
            ContractTermsAnalysis pending = analysis(Status.PENDING);
            ContractDocument doc = new ContractDocument();
            doc.setExtractedText(TEXT);
            when(repository.findByStatusAndStartedAtBefore(eq(Status.RUNNING), any())).thenReturn(List.of());
            when(repository.findFirstByStatusOrderByRequestedAtAsc(Status.PENDING)).thenReturn(Optional.of(pending));
            when(repository.claim(pending.getId(), NOW)).thenReturn(1);
            when(repository.findById(pending.getId())).thenReturn(Optional.of(pending));
            when(documents.findById(DOC)).thenReturn(Optional.of(doc));
            when(model.read(any())).thenReturn(Map.of(
                    Field.NOTICE_DAYS, found("60", "giorni", "almeno 60 (sessanta) giorni prima della scadenza"),
                    Field.RENEWAL_MONTHS, found("24", "mesi", "periodi di ventiquattro mesi")));

            service(true).processNext();

            assertThat(pending.getStatus()).isEqualTo(Status.DONE);
            assertThat(pending.getResultJson()).contains("NOTICE_DAYS").doesNotContain("RENEWAL_MONTHS");
        }

        @Test
        @DisplayName("once read, the terms are those the rules and the model agree on")
        void doneShowsAgreement() {
            ContractTermsAnalysis done = analysis(Status.DONE);
            done.setResultJson("{\"NOTICE_DAYS\":{\"status\":\"found\",\"value\":\"60\",\"unit\":\"giorni\","
                    + "\"quote\":\"almeno 60 (sessanta) giorni prima della scadenza\"}}");
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.of(done));

            ContractTermsDTO view = service(true).view(ORG, DOC, TEXT, rules());

            assertThat(view.aiStatus()).isEqualTo(AiStatus.DONE);
            assertThat(view.terms()).extracting(Term::field).containsExactly(Field.NOTICE_DAYS);
        }

        @Test
        @DisplayName("a model that cannot answer marks the reading unavailable, with a code and no text")
        void modelFails() {
            ContractTermsAnalysis pending = analysis(Status.PENDING);
            ContractDocument doc = new ContractDocument();
            doc.setExtractedText(TEXT);
            when(repository.findByStatusAndStartedAtBefore(eq(Status.RUNNING), any())).thenReturn(List.of());
            when(repository.findFirstByStatusOrderByRequestedAtAsc(Status.PENDING)).thenReturn(Optional.of(pending));
            when(repository.claim(pending.getId(), NOW)).thenReturn(1);
            when(repository.findById(pending.getId())).thenReturn(Optional.of(pending));
            when(documents.findById(DOC)).thenReturn(Optional.of(doc));
            when(model.read(any())).thenThrow(new ContractTermsModelException("timeout", null));

            service(true).processNext();

            assertThat(pending.getStatus()).isEqualTo(Status.FAILED);
            assertThat(pending.getErrorCode()).isEqualTo("timeout");
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.of(pending));
            assertThat(service(true).view(ORG, DOC, TEXT, rules()).aiStatus()).isEqualTo(AiStatus.UNAVAILABLE);
        }

        @Test
        @DisplayName("a reading claimed by another worker, or of a changed text, is not read")
        void claimedOrChanged() {
            ContractTermsAnalysis pending = analysis(Status.PENDING);
            when(repository.findByStatusAndStartedAtBefore(eq(Status.RUNNING), any())).thenReturn(List.of());
            when(repository.findFirstByStatusOrderByRequestedAtAsc(Status.PENDING)).thenReturn(Optional.of(pending));
            when(repository.claim(pending.getId(), NOW)).thenReturn(0);
            service(true).processNext();
            verify(model, never()).read(any());

            ContractDocument doc = new ContractDocument();
            doc.setExtractedText(TEXT + " (nuova versione)");
            when(repository.claim(pending.getId(), NOW)).thenReturn(1);
            when(repository.findById(pending.getId())).thenReturn(Optional.of(pending));
            when(documents.findById(DOC)).thenReturn(Optional.of(doc));
            service(true).processNext();
            verify(model, never()).read(any());
            assertThat(pending.getErrorCode()).isEqualTo("text_changed");
        }

        @Test
        @DisplayName("a reading running past the limit is given up")
        void stuck() {
            ContractTermsAnalysis running = analysis(Status.RUNNING);
            running.setStartedAt(NOW.minus(Duration.ofMinutes(20)));
            when(repository.findByStatusAndStartedAtBefore(Status.RUNNING, NOW.minus(Duration.ofMinutes(15))))
                    .thenReturn(List.of(running));
            when(repository.findFirstByStatusOrderByRequestedAtAsc(Status.PENDING)).thenReturn(Optional.empty());

            service(true).processNext();

            assertThat(running.getStatus()).isEqualTo(Status.FAILED);
            assertThat(running.getErrorCode()).isEqualTo("stuck");
        }
    }

    @Test
    @DisplayName("a JVM without SHA-256 fails loudly instead of keying every text the same")
    void sha256Unavailable() {
        try (MockedStatic<MessageDigest> digests = mockStatic(MessageDigest.class)) {
            digests.when(() -> MessageDigest.getInstance("SHA-256")).thenThrow(new NoSuchAlgorithmException("none"));

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> ContractTermsAnalysisService.sha256(TEXT))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    @DisplayName("the remaining paths")
    class Edges {

        @Test
        @DisplayName("switched on without a model configured: the rules as always, and the worker idles")
        void onWithoutAModel() {
            when(provider.getIfAvailable()).thenReturn(null);

            assertThat(service(true).view(ORG, DOC, TEXT, rules()).aiStatus()).isEqualTo(AiStatus.DISABLED);
            service(true).processNext();

            verify(repository, never()).findFirstByStatusOrderByRequestedAtAsc(any());
        }

        @Test
        @DisplayName("nobody signed in is not the public demo: the reading is offered")
        void noSessionIsNotTheDemo() {
            SecurityContextHolder.clearContext();
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.empty());

            assertThat(service(true).view(ORG, DOC, TEXT, rules()).aiStatus()).isEqualTo(AiStatus.NOT_REQUESTED);
        }

        @Test
        @DisplayName("asking again for a reading already queued or done changes nothing")
        void requestAgain() {
            ContractTermsAnalysis queued = analysis(Status.PENDING);
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.of(queued));

            service(true).request(ORG, DOC, TEXT);

            verify(repository, never()).save(any());
            assertThat(queued.getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("a document gone meanwhile is not read")
        void documentGone() {
            ContractTermsAnalysis pending = analysis(Status.PENDING);
            when(repository.findByStatusAndStartedAtBefore(eq(Status.RUNNING), any())).thenReturn(List.of());
            when(repository.findFirstByStatusOrderByRequestedAtAsc(Status.PENDING)).thenReturn(Optional.of(pending));
            when(repository.claim(pending.getId(), NOW)).thenReturn(1);
            when(repository.findById(pending.getId())).thenReturn(Optional.of(pending));
            when(documents.findById(DOC)).thenReturn(Optional.empty());
            service(true).processNext();
            verify(model, never()).read(any());
            assertThat(pending.getErrorCode()).isEqualTo("text_changed");
        }

        @Test
        @DisplayName("a reading done without a stored result proposes nothing")
        void doneWithoutResult() {
            ContractTermsAnalysis done = analysis(Status.DONE);
            when(repository.findByOrgIdAndDocumentIdAndTextSha256(eq(ORG), eq(DOC), anyString())).thenReturn(Optional.of(done));

            ContractTermsDTO view = service(true).view(ORG, DOC, TEXT, rules());

            assertThat(view.aiStatus()).isEqualTo(AiStatus.DONE);
            assertThat(view.terms()).isEmpty();
        }

        @Test
        @DisplayName("no text hashes like an empty one")
        void nullText() {
            assertThat(ContractTermsAnalysisService.sha256(null)).isEqualTo(ContractTermsAnalysisService.sha256(""));
        }
    }
}
