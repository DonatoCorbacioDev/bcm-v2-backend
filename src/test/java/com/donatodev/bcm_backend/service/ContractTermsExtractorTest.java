/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.donatodev.bcm_backend.dto.ContractTermsDTO.Field;
import com.donatodev.bcm_backend.dto.ContractTermsDTO.Term;

/** Edge cases around the corpus evaluation (ContractTermsExtractorEvaluationTest). */
@DisplayName("ContractTermsExtractor edge cases")
class ContractTermsExtractorTest {

    private final ContractTermsExtractor extractor = new ContractTermsExtractor();

    private Term only(List<Term> terms, Field field) {
        return terms.stream().filter(t -> t.field() == field).findFirst().orElse(null);
    }

    @Test
    @DisplayName("No text, no terms")
    void emptyText() {
        assertThat(extractor.extract(null)).isEmpty();
        assertThat(extractor.extract("   ")).isEmpty();
    }

    @Test
    @DisplayName("Each term carries the sentence it comes from and how the text says it")
    void keepsSourceSentence() {
        List<Term> terms = extractor.extract("""
                Art. 3 - Rinnovo.

                Il contratto si rinnova tacitamente salvo disdetta con preavviso di tre mesi.""");

        Term notice = only(terms, Field.NOTICE_DAYS);
        assertThat(notice.value()).isEqualTo("90");
        assertThat(notice.asWritten()).isEqualTo("3 mesi");
        assertThat(notice.sentence()).isEqualTo("Il contratto si rinnova tacitamente salvo disdetta con preavviso di tre mesi.");
        assertThat(only(terms, Field.AUTO_RENEW).value()).isEqualTo("true");
    }

    @Test
    @DisplayName("An accent written as letter + combining mark (some PDFs) reads like the composed letter")
    void decomposedAccent() {
        // "è" as "e" + U+0300: without canonical equivalence "rinnovo tacito è
        // escluso" would miss the exclusion and read "rinnovo tacito" as a renewal.
        List<Term> terms = extractor.extract("Il rinnovo tacito è escluso.");

        assertThat(only(terms, Field.AUTO_RENEW).value()).isEqualTo("false");
    }

    @Test
    @DisplayName("A one-month notice reads as \"1 mese\"")
    void singularMonth() {
        Term notice = only(extractor.extract("Salvo disdetta con preavviso di un mese."), Field.NOTICE_DAYS);
        assertThat(notice.value()).isEqualTo("30");
        assertThat(notice.asWritten()).isEqualTo("1 mese");
    }

    @Test
    @DisplayName("A date that doesn't exist is not a value")
    void impossibleDate() {
        assertThat(only(extractor.extract("Il contratto decorre dal 31/02/2026."), Field.START_DATE)).isNull();
    }

    @Test
    @DisplayName("A start after the end means a misreading: neither date is proposed")
    void startAfterEnd() {
        List<Term> terms = extractor.extract("Il servizio decorre dal 1 marzo 2027. Il contratto scade il 1 marzo 2026.");
        assertThat(only(terms, Field.START_DATE)).isNull();
        assertThat(only(terms, Field.END_DATE)).isNull();
    }

    @Test
    @DisplayName("A renewal for a triennio is 36 months; years count as 12 months each")
    void multiYearRenewals() {
        assertThat(only(extractor.extract("Salvo disdetta il contratto si rinnova per un ulteriore triennio."),
                Field.RENEWAL_MONTHS).value()).isEqualTo("36");
        assertThat(only(extractor.extract("Il contratto si rinnova tacitamente per ulteriori 2 anni."),
                Field.RENEWAL_MONTHS).value()).isEqualTo("24");
    }

    @Test
    @DisplayName("Reads the public demo's sample PDF (scripts/demo_contract_pdf.py) end to end, through PDFBox")
    void readsDemoPdf() throws java.io.IOException {
        byte[] pdf;
        try (java.io.InputStream in = getClass().getResourceAsStream("/contract-terms/demo-maintenance.pdf")) {
            pdf = in.readAllBytes();
        }
        // Text-based PDF: OCR is never reached, so no OcrService is needed.
        String text = new PdfBoxService(null).extractRawText(pdf);

        java.util.Map<Field, String> values = new java.util.EnumMap<>(Field.class);
        extractor.extract(text).forEach(t -> values.put(t.field(), t.value()));
        assertThat(values).containsExactlyInAnyOrderEntriesOf(java.util.Map.of(
                Field.AUTO_RENEW, "true", Field.NOTICE_DAYS, "90", Field.RENEWAL_MONTHS, "12",
                Field.START_DATE, "2025-11-23", Field.END_DATE, "2026-11-23"));
    }

    @Test
    @DisplayName("A very long sentence is cut for display, not dropped")
    void longSentence() {
        String filler = "parola ".repeat(120);
        Term renew = only(extractor.extract("Il contratto si rinnova tacitamente " + filler + "fine."), Field.AUTO_RENEW);
        assertThat(renew.sentence()).endsWith("…").hasSizeLessThanOrEqualTo(401);
    }

    @Test
    @DisplayName("Blank lines before the text are skipped, not read as an empty sentence")
    void leadingBlankLines() {
        List<Term> terms = extractor.extract("""


                Il contratto si rinnova tacitamente.""");

        assertThat(only(terms, Field.AUTO_RENEW).sentence()).isEqualTo("Il contratto si rinnova tacitamente.");
    }

    @Test
    @DisplayName("\"60 (sessanta) giorni\": the digits with the word in brackets, as real contracts write it")
    void digitsThenWordInBrackets() {
        Term notice = only(extractor.extract(
                "Il contratto si rinnova tacitamente salvo disdetta almeno 60 (sessanta) giorni prima della scadenza."),
                Field.NOTICE_DAYS);
        assertThat(notice.value()).isEqualTo("60");

        Term months = only(extractor.extract("Salvo disdetta almeno 6 (sei) mesi prima del termine."), Field.NOTICE_DAYS);
        assertThat(months.value()).isEqualTo("180");
        assertThat(months.asWritten()).isEqualTo("6 mesi");
    }

    @Test
    @DisplayName("The notice to change prices or to leave early is not the notice that stops a renewal")
    void otherNoticesAreNotTheCancellationNotice() {
        List<Term> terms = extractor.extract("""
                Il contratto si rinnova tacitamente salvo disdetta inviata almeno 90 giorni prima della scadenza.
                In occasione di ciascun rinnovo il Fornitore può variare i corrispettivi con preavviso di 200 giorni.
                Il Cliente può recedere dal rinnovo in ogni momento con preavviso di 30 giorni.""");

        assertThat(only(terms, Field.NOTICE_DAYS).value()).isEqualTo("90");
    }

    @Test
    @DisplayName("A notice read where the cancellation is named wins over one read near a renewal")
    void cancellationSentenceWins() {
        List<Term> terms = extractor.extract("""
                Il contratto si rinnova tacitamente per un anno, con preavviso di 15 giorni sulla data di attivazione.
                La disdetta va inviata a mezzo PEC almeno 45 giorni prima della scadenza.""");

        assertThat(only(terms, Field.NOTICE_DAYS).value()).isEqualTo("45");
    }

    @Test
    @DisplayName("A notice past the 400th character of a long clause is read; the sentence shown is still cut")
    void noticeInALongSentence() {
        String filler = "parola ".repeat(80);
        Term notice = only(extractor.extract("Il contratto si rinnova tacitamente " + filler
                + "salvo disdetta da inviarsi con un preavviso di almeno 120 giorni."), Field.NOTICE_DAYS);

        assertThat(notice.value()).isEqualTo("120");
        assertThat(notice.sentence()).endsWith("…").hasSizeLessThanOrEqualTo(401);
    }

    @Test
    @DisplayName("A list of notices per service running into the next sentence proposes nothing")
    void noticeListRunsIntoTheNextSentence() {
        List<Term> terms = extractor.extract("""
                Il Cliente può impedire il rinnovo inviando disdetta entro i seguenti termini: Server dedicati: \
                preavviso di almeno 21 (ventuno) giorni prima della data di rinnovo. Tutti gli altri servizi: \
                preavviso di almeno 15 (quindici) giorni prima della data di rinnovo.""");

        assertThat(only(terms, Field.NOTICE_DAYS)).isNull();
    }

    @Test
    @DisplayName("A withdrawal notice in the next sentence does not hide the cancellation notice")
    void withdrawalInTheNextSentenceIsNotAList() {
        List<Term> terms = extractor.extract("""
                Il contratto si rinnova tacitamente salvo disdetta almeno 60 giorni prima della scadenza. \
                Il Cliente può recedere prima della scadenza con preavviso di 30 giorni.""");

        assertThat(only(terms, Field.NOTICE_DAYS).value()).isEqualTo("60");
    }

    @Test
    @DisplayName("Two different cancellation notices still propose nothing")
    void disagreeingCancellationNotices() {
        List<Term> terms = extractor.extract("""
                Servizio A: salvo disdetta almeno 30 giorni prima della scadenza.
                Servizio B: salvo disdetta almeno 60 giorni prima della scadenza.""");

        assertThat(only(terms, Field.NOTICE_DAYS)).isNull();
    }

    @Test
    @DisplayName("Dropping two impossible dates keeps the other values read from the text")
    void startAfterEndKeepsOtherTerms() {
        List<Term> terms = extractor.extract(
                "Il contratto decorre dal 1 marzo 2027. Il contratto scade il 31 dicembre 2026. Si rinnova tacitamente.");

        assertThat(terms).extracting(Term::field).containsExactly(Field.AUTO_RENEW);
    }

    @Test
    void aSentenceLongerThanTheReadLimitIsCutNotDropped() {
        String endless = "Il contratto si rinnova tacitamente di anno in anno salvo disdetta " + "e ".repeat(1200);

        assertThat(extractor.extract(endless)).allSatisfy(term ->
                assertThat(term.sentence() == null ? 0 : term.sentence().length()).isLessThanOrEqualTo(2000));
    }
}
