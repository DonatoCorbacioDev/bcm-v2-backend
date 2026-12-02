/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.security.SecurityEvents;

@DisplayName("UploadChecks.invoiceBatch: many invoices, and the Cassetto fiscale's ZIP, safely")
class InvoiceBatchChecksTest {

    private static final byte[] XML = "<?xml version=\"1.0\"?><p:FatturaElettronica/>".getBytes(StandardCharsets.UTF_8);

    private MalwareScanner scanner;
    private UploadChecks checks;

    @BeforeEach
    void setUp() {
        scanner = mock(MalwareScanner.class);
        when(scanner.scan(any())).thenReturn(Optional.empty());
        checks = new UploadChecks(scanner, mock(SecurityEvents.class));
    }

    private static MultipartFile file(String name, byte[] content) {
        return new MockMultipartFile("files", name, "application/octet-stream", content);
    }

    /** A ZIP of {name, content} pairs; a null content is a folder. */
    private static byte[] zip(Object... nameAndContent) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int i = 0; i < nameAndContent.length; i += 2) {
                zip.putNextEntry(new ZipEntry((String) nameAndContent[i]));
                if (nameAndContent[i + 1] != null) {
                    zip.write((byte[]) nameAndContent[i + 1]);
                }
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test
    @DisplayName("takes loose .xml and .p7m files as they are")
    void looseFiles() throws Exception {
        List<UploadChecks.BatchFile> batch = checks.invoiceBatch(List.of(
                file("IT01234567890_00001.xml", XML), file("IT01234567890_00002.XML.P7M", "firmata".getBytes())));

        assertThat(batch).extracting(UploadChecks.BatchFile::name)
                .containsExactly("IT01234567890_00001.xml", "IT01234567890_00002.XML.P7M");
    }

    @Test
    @DisplayName("from a ZIP takes only the invoices: no folders, SdI metadata, other files or ZIPs inside")
    void zipKeepsOnlyInvoices() throws Exception {
        byte[] archive = zip(
                "novembre/", null,
                "novembre/IT01234567890_00001.xml", XML,
                "novembre/IT01234567890_00001_MT_001.xml", XML,
                "IT01234567890_00002.xml.p7m", "firmata".getBytes(),
                "leggimi.txt", "ciao".getBytes(),
                "altro.zip", zip("dentro.xml", XML));

        List<UploadChecks.BatchFile> batch = checks.invoiceBatch(List.of(file("fatture-novembre.zip", archive)));

        assertThat(batch).extracting(UploadChecks.BatchFile::name)
                .containsExactly("IT01234567890_00001.xml", "IT01234567890_00002.xml.p7m");
        verify(scanner).scan(archive);
    }

    @Test
    @DisplayName("refuses more than 100 invoices, loose or zipped")
    void refusesTooMany() throws Exception {
        List<MultipartFile> many = new ArrayList<>();
        for (int i = 0; i <= UploadChecks.MAX_BATCH_INVOICES; i++) {
            many.add(file("f" + i + ".xml", XML));
        }
        Object[] entries = new Object[(UploadChecks.MAX_BATCH_INVOICES + 1) * 2];
        for (int i = 0; i <= UploadChecks.MAX_BATCH_INVOICES; i++) {
            entries[2 * i] = "f" + i + ".xml";
            entries[2 * i + 1] = XML;
        }
        byte[] archive = zip(entries);

        assertThatThrownBy(() -> checks.invoiceBatch(many)).hasMessageContaining("al massimo 100");
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("tante.zip", archive)))).hasMessageContaining("al massimo 100");
    }

    @Test
    @DisplayName("stops a ZIP bomb: an invoice over 5 MB once opened, or too much opened in all")
    void stopsZipBombs() throws Exception {
        byte[] huge = new byte[(int) UploadChecks.MAX_XML_BYTES + 1];
        byte[] oneTooLarge = zip("bomba.xml", huge);
        byte[] almost = new byte[(int) UploadChecks.MAX_XML_BYTES - 1];
        Object[] entries = new Object[22];
        for (int i = 0; i < 11; i++) {
            entries[2 * i] = "parte" + i + ".xml";
            entries[2 * i + 1] = almost;
        }
        byte[] tooMuchInAll = zip(entries);

        assertThat(oneTooLarge).hasSizeLessThan(100_000);
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("a.zip", oneTooLarge)))).hasMessageContaining("5 MB");
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("b.zip", tooMuchInAll))))
                .hasMessage("Lo ZIP è troppo grande una volta aperto");
    }

    @Test
    @DisplayName("refuses a broken ZIP, another kind of file, an empty batch, and a ZIP with no invoice")
    void refusesTheRest() throws Exception {
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("rotto.zip", "PK\u0003\u0004rotto".getBytes()))))
                .hasMessage("Lo ZIP non è leggibile");
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("finto.zip", "non sono uno zip".getBytes()))))
                .hasMessage("Lo ZIP non è leggibile");
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("fattura.pdf", "%PDF".getBytes()))))
                .hasMessageContaining("Carica file .zip, .xml o .p7m");
        assertThatThrownBy(() -> checks.invoiceBatch(List.of()))
                .hasMessage("Nessun file da caricare");
        byte[] noInvoice = zip("leggimi.txt", "ciao".getBytes());
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("vuoto.zip", noInvoice))))
                .hasMessageContaining("Nessuna fattura trovata");
    }

    @Test
    @DisplayName("a ZIP of more than 300 entries is refused before reading them, even with no invoice inside")
    void refusesTooManyEntries() throws Exception {
        Object[] entries = new Object[2 * (UploadChecks.MAX_BATCH_ZIP_ENTRIES + 1)];
        for (int i = 0; i < entries.length; i += 2) {
            entries[i] = "nota-" + i + ".txt";
            entries[i + 1] = "x".getBytes();
        }
        byte[] archive = zip(entries);

        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("tante-note.zip", archive))))
                .hasMessageContaining("100");
    }

    @Test
    @DisplayName("a ZIP whose compressed data is damaged is refused as unreadable")
    void refusesDamagedData() throws Exception {
        byte[] archive = zip("IT01234567890_00001.xml", "<p:FatturaElettronica>".repeat(200).getBytes());
        // Past the local header (30 bytes and the name): the deflated data, overwritten.
        int data = 30 + "IT01234567890_00001.xml".length();
        for (int i = data; i < data + 20; i++) {
            archive[i] = (byte) 0xFF;
        }

        assertThatThrownBy(() -> checks.invoiceBatch(List.of(file("rovinato.zip", archive))))
                .hasMessage("Lo ZIP non è leggibile");
    }

    @Test
    @DisplayName("two batch files are equal by name and content, and print without the content")
    void batchFileValue() {
        UploadChecks.BatchFile one = new UploadChecks.BatchFile("a.xml", XML);
        UploadChecks.BatchFile same = new UploadChecks.BatchFile("a.xml", XML.clone());

        assertThat(one).isEqualTo(same).hasSameHashCodeAs(same)
                .isNotEqualTo(new UploadChecks.BatchFile("b.xml", XML))
                .isNotEqualTo(new UploadChecks.BatchFile("a.xml", new byte[] {1}))
                .isNotEqualTo("a.xml")
                .hasToString("BatchFile[a.xml, " + XML.length + " bytes]");
    }

    @Test
    @DisplayName("no list, a missing file or a file without a name: refused, never a crash")
    void refusesMissingFiles() {
        assertThatThrownBy(() -> checks.invoiceBatch(null)).hasMessage("Nessun file da caricare");

        List<MultipartFile> withAHole = java.util.Arrays.asList((MultipartFile) null);
        assertThatThrownBy(() -> checks.invoiceBatch(withAHole)).hasMessageContaining("Carica file .zip, .xml o .p7m");

        MultipartFile nameless = mock(MultipartFile.class);
        when(nameless.getOriginalFilename()).thenReturn(null);
        assertThatThrownBy(() -> checks.invoiceBatch(List.of(nameless))).hasMessageContaining("Carica file .zip, .xml o .p7m");
    }

    @Test
    @DisplayName("an invoice with no name is read as plain XML, and a missing upload is refused")
    void namelessInvoice() {
        assertThat(checks.fatturaPaContent(null, XML)).isEqualTo(XML);
        assertThatThrownBy(() -> checks.fatturaPa(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
