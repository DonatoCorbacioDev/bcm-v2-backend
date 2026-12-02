/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.upload;

import java.io.IOException;
import java.util.Locale;
import java.util.Optional;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import com.donatodev.bcm_backend.util.Generated;
import com.donatodev.bcm_backend.exception.UnsafeFileException;
import com.donatodev.bcm_backend.security.SecurityEvents;

/**
 * The one way into the application for an uploaded file (OWASP File Upload
 * Cheat Sheet). Each kind of file the app accepts has its own method, and
 * nothing else is accepted (allowlist); each checks, in order:
 * <ol>
 * <li>not empty, and not over that kind's size limit;</li>
 * <li>the extension of the name it was sent with;</li>
 * <li>the first bytes: what the file really is, whatever it is called or
 *     whatever type the browser declared (never trusted);</li>
 * <li>the antivirus ({@link MalwareScanner}), before anything parses it;</li>
 * <li>for a PDF, its structure: PDFBox must open it, it must have a page and
 *     no active content ({@link PdfActiveContent}).</li>
 * </ol>
 * The FatturaPA XML is then validated against the official schema by its
 * parser, and the spreadsheet opened as .xlsx only, by the import. A file
 * refused as dangerous is recorded as a security event.
 */
@Component
public class UploadChecks {

    /** Contract documents. */
    public static final long MAX_PDF_BYTES = 10L * 1024 * 1024;
    /** FatturaPA invoices: a few KB in practice, 5 MB is the SdI's own limit. */
    public static final long MAX_XML_BYTES = 5L * 1024 * 1024;
    /** Contract import spreadsheets: 5000 rows are well under 1 MB. */
    public static final long MAX_XLSX_BYTES = 5L * 1024 * 1024;

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};
    /** A ZIP archive's local file header: an .xlsx is one. */
    private static final byte[] ZIP_MAGIC = {'P', 'K', 3, 4};
    private static final int XML_SNIFF = 1024;

    private final MalwareScanner scanner;
    private final SecurityEvents securityEvents;

    public UploadChecks(MalwareScanner scanner, SecurityEvents securityEvents) {
        this.scanner = scanner;
        this.securityEvents = securityEvents;
    }

    /** A contract document: a real, readable PDF with no active content. Returns its bytes. */
    public byte[] pdf(MultipartFile file) throws IOException {
        byte[] bytes = common(file, MAX_PDF_BYTES, "10 MB", ".pdf", "Sono supportati solo file PDF");
        if (!startsWith(bytes, PDF_MAGIC)) {
            throw new IllegalArgumentException("Sono supportati solo file PDF");
        }
        scan(bytes, "pdf");
        Optional<PdfProblem> problem = pdfStructure(bytes);
        if (problem.isPresent()) {
            if (problem.get().unsafe()) {
                securityEvents.recordEvent(SecurityEvents.Type.UNSAFE_UPLOAD, "pdf " + problem.get().reason());
                throw new UnsafeFileException(problem.get().message());
            }
            throw new IllegalArgumentException(problem.get().message());
        }
        return bytes;
    }

    /**
     * Why a PDF already stored would be refused if it were uploaded today
     * ("active content: JS", "malware: Eicar-Test-Signature", ...), or empty
     * when it passes: the same checks as {@link #pdf}, on the content alone.
     * Records nothing: the caller decides what a finding means.
     *
     * @throws com.donatodev.bcm_backend.exception.MalwareScanUnavailableException when ClamAV gives no clear answer
     */
    public Optional<String> recheckPdf(byte[] bytes) {
        if (bytes.length == 0 || !startsWith(bytes, PDF_MAGIC)) {
            return Optional.of("not a pdf");
        }
        Optional<String> signature = scanner.scan(bytes);
        if (signature.isPresent()) {
            return Optional.of("malware: " + signature.get());
        }
        return pdfStructure(bytes).map(PdfProblem::reason);
    }

    /**
     * As {@link #recheckPdf}, for a FatturaPA invoice already stored.
     *
     * @throws com.donatodev.bcm_backend.exception.MalwareScanUnavailableException when ClamAV gives no clear answer
     */
    public Optional<String> recheckFatturaPa(byte[] bytes) {
        if (!looksLikeXml(bytes)) {
            return Optional.of("not xml");
        }
        return scanner.scan(bytes).map(signature -> "malware: " + signature);
    }

    /** Whether the antivirus really runs: a recheck with it off would call everything clean. */
    public boolean scanning() {
        return scanner.enabled();
    }

    /** What is wrong with a PDF's structure: a reason for the record, a message for the user. */
    private record PdfProblem(String reason, String message, boolean unsafe) {
    }

    private static Optional<PdfProblem> pdfStructure(byte[] bytes) {
        try {
            return inspectPdf(bytes);
        } catch (InvalidPasswordException e) {
            return Optional.of(new PdfProblem("password protected",
                    "I PDF protetti da password non sono supportati", false));
        } catch (IOException e) {
            return Optional.of(new PdfProblem("unreadable", "Il file non è un PDF valido", false));
        }
    }

    /** Looked at once open; an unreadable or locked file is reported by the caller. */
    private static Optional<PdfProblem> inspectPdf(byte[] bytes) throws IOException {
        return withPdf(bytes, document -> {
            if (document.getNumberOfPages() < 1) {
                return Optional.of(new PdfProblem("no pages", "Il PDF non contiene pagine", false));
            }
            return PdfActiveContent.find(document).map(active -> new PdfProblem("active content: " + active,
                    "Il PDF contiene contenuti attivi (JavaScript, azioni automatiche "
                    + "o file incorporati) e non può essere caricato", true));
        });
    }

    // Only the opening and closing, as PdfBoxService.withDocument: @Generated leaves out of
    // coverage the compiler's null check on the resource, which Loader.loadPDF never returns.
    @Generated
    private static <T> T withPdf(byte[] bytes, java.util.function.Function<PDDocument, T> action) throws IOException {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            return action.apply(document);
        }
    }

    /**
     * A FatturaPA invoice: an XML file, or the same XML signed (".xml.p7m", as
     * invoices often arrive from the SdI or an accountant). Returns the XML's
     * bytes; the schema is checked by its parser. Both the signed file and the
     * XML taken out of it go through the antivirus.
     */
    public byte[] fatturaPa(MultipartFile file) throws IOException {
        String name = file == null ? null : file.getOriginalFilename();
        boolean signed = name != null && name.toLowerCase(Locale.ROOT).endsWith(SIGNED_EXTENSION);
        byte[] bytes = common(file, MAX_XML_BYTES, "5 MB", signed ? SIGNED_EXTENSION : ".xml", NOT_AN_INVOICE);
        return fatturaPaContent(name, bytes);
    }

    /**
     * The XML of one invoice whose size is already bounded (an upload, or a
     * file out of a batch): taken out of its signature when the name says
     * ".p7m", checked to be XML, and through the antivirus (the signed file
     * too).
     */
    public byte[] fatturaPaContent(String name, byte[] bytes) {
        boolean signed = name != null && name.toLowerCase(Locale.ROOT).endsWith(SIGNED_EXTENSION);
        byte[] xml = bytes;
        if (signed) {
            scan(bytes, "p7m");
            xml = SignedInvoices.unwrap(bytes, (int) MAX_XML_BYTES);
        }
        if (!looksLikeXml(xml)) {
            throw new IllegalArgumentException(NOT_AN_INVOICE);
        }
        scan(xml, "xml");
        return xml;
    }

    /** One invoice of a batch, a file or a ZIP entry: its name (no folders) and bytes, size bounded. */
    public record BatchFile(String name, byte[] bytes) {

        // Equal by content, like a String: the record's own methods would compare the array by reference.
        @Override
        public boolean equals(Object other) {
            return other instanceof BatchFile(String otherName, byte[] otherBytes)
                    && name.equals(otherName) && java.util.Arrays.equals(bytes, otherBytes);
        }

        @Override
        public int hashCode() {
            return 31 * name.hashCode() + java.util.Arrays.hashCode(bytes);
        }

        /** The name and the size only: never the invoice's content in a log. */
        @Override
        public String toString() {
            return "BatchFile[" + name + ", " + bytes.length + " bytes]";
        }
    }

    /** A batch: at most this many invoices, so one request stays a few seconds. */
    public static final int MAX_BATCH_INVOICES = 100;
    /** A ZIP: the request limit of the application (spring.servlet.multipart: 10 MB). */
    public static final long MAX_BATCH_ZIP_BYTES = 10L * 1024 * 1024;
    /** Entries read in a ZIP, metadata and folders included: a ZIP of a million tiny files is refused. */
    static final int MAX_BATCH_ZIP_ENTRIES = 300;
    /** Bytes ever decompressed from one batch: a ZIP bomb stops here. */
    static final long MAX_BATCH_EXPANDED_BYTES = 50L * 1024 * 1024;
    private static final String NOT_A_BATCH =
            "Carica file .zip, .xml o .p7m: le fatture FatturaPA, anche firmate, o lo ZIP del cassetto fiscale";
    private static final String TOO_MANY_INVOICES =
            "Troppe fatture in una volta: al massimo " + MAX_BATCH_INVOICES + ". Dividile in più caricamenti";
    private static final String BAD_ZIP = "Lo ZIP non è leggibile";
    private static final java.util.regex.Pattern SDI_METADATA =
            java.util.regex.Pattern.compile("(?i).*_MT_\\d+\\.xml$");

    /**
     * The invoices of a batch: .xml and .p7m files as they are, and those
     * inside .zip files (as the Cassetto fiscale gives them). In a ZIP only
     * .xml and .p7m are taken: folders, other files, ZIPs inside the ZIP and
     * the SdI's metadata files ("..._MT_001.xml") are left out. Each ZIP goes
     * through the antivirus; each invoice will too, in
     * {@link #fatturaPaContent}.
     *
     * @throws IllegalArgumentException with the user's words, when a file is
     *         of another kind, too large, too many, or a broken ZIP
     */
    public java.util.List<BatchFile> invoiceBatch(java.util.List<MultipartFile> files) throws IOException {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("Nessun file da caricare");
        }
        java.util.List<BatchFile> batch = new java.util.ArrayList<>();
        long[] expanded = {0};
        for (MultipartFile file : files) {
            addToBatch(file, batch, expanded);
            if (batch.size() > MAX_BATCH_INVOICES) {
                throw new IllegalArgumentException(TOO_MANY_INVOICES);
            }
        }
        if (batch.isEmpty()) {
            throw new IllegalArgumentException("Nessuna fattura trovata: servono file .xml o .p7m, anche dentro lo ZIP");
        }
        return batch;
    }

    /** One uploaded file of a batch: a ZIP opened into its invoices, an invoice as it is, anything else refused. */
    private void addToBatch(MultipartFile file, java.util.List<BatchFile> batch, long[] expanded) throws IOException {
        String name = file == null ? null : file.getOriginalFilename();
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) {
            byte[] zip = common(file, MAX_BATCH_ZIP_BYTES, "10 MB", ".zip", NOT_A_BATCH);
            if (!startsWith(zip, ZIP_MAGIC)) {
                throw new IllegalArgumentException(BAD_ZIP);
            }
            scan(zip, "zip");
            expandInvoices(zip, batch, expanded);
        } else if (lower.endsWith(".xml") || lower.endsWith(SIGNED_EXTENSION)) {
            byte[] bytes = common(file, MAX_XML_BYTES, "5 MB", lower.endsWith(".xml") ? ".xml" : SIGNED_EXTENSION,
                    NOT_A_BATCH);
            batch.add(new BatchFile(baseName(name), bytes));
        } else {
            throw new IllegalArgumentException(NOT_A_BATCH);
        }
    }

    private static void expandInvoices(byte[] zip, java.util.List<BatchFile> batch, long[] expanded) {
        byte[] buffer = new byte[8192];
        int entries = 0;
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            for (java.util.zip.ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                if (++entries > MAX_BATCH_ZIP_ENTRIES) {
                    throw new IllegalArgumentException(TOO_MANY_INVOICES);
                }
                String name = baseName(entry.getName());
                byte[] invoice = isInvoiceEntry(entry, name) ? readEntry(in, buffer, name, expanded) : new byte[0];
                if (invoice.length > 0) {
                    batch.add(new BatchFile(name, invoice));
                }
                if (batch.size() > MAX_BATCH_INVOICES) {
                    throw new IllegalArgumentException(TOO_MANY_INVOICES);
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException(BAD_ZIP, e);
        }
        // A truncated ZIP reads as an empty one: say it is broken, not "no invoice".
        if (entries == 0) {
            throw new IllegalArgumentException(BAD_ZIP);
        }
    }

    /** An invoice in a ZIP: an .xml or .p7m file, never a folder or the SdI's metadata ("..._MT_001.xml"). */
    private static boolean isInvoiceEntry(java.util.zip.ZipEntry entry, String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        boolean invoice = lower.endsWith(".xml") || lower.endsWith(SIGNED_EXTENSION);
        return !entry.isDirectory() && invoice && !SDI_METADATA.matcher(name).matches();
    }

    /**
     * One entry's bytes, read in bounded steps: the whole batch stops at
     * MAX_BATCH_EXPANDED_BYTES (a ZIP bomb), one invoice at MAX_XML_BYTES.
     */
    private static byte[] readEntry(java.util.zip.ZipInputStream in, byte[] buffer, String name, long[] expanded)
            throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int read = in.read(buffer); read > 0; read = in.read(buffer)) {
            expanded[0] += read;
            if (expanded[0] > MAX_BATCH_EXPANDED_BYTES) {
                throw new IllegalArgumentException("Lo ZIP è troppo grande una volta aperto");
            }
            if (out.size() + read > MAX_XML_BYTES) {
                throw new IllegalArgumentException("Una fattura nello ZIP supera il limite di 5 MB: " + name);
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    /** "cartella/IT0123_00001.xml" is "IT0123_00001.xml": folders in a ZIP mean nothing here. */
    // Never null: a loose file's name ends in .xml or .p7m to get here, a ZIP entry always has one.
    private static String baseName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return path.substring(slash + 1);
    }

    /** The extension of a signed invoice: "fattura.xml.p7m". */
    public static final String SIGNED_EXTENSION = ".p7m";
    private static final String NOT_AN_INVOICE = "Sono supportati solo file XML FatturaPA, anche firmati (.p7m)";

    /** A contract import spreadsheet: an .xlsx archive (opened as .xlsx only by the import). Returns its bytes. */
    public byte[] xlsx(MultipartFile file) throws IOException {
        byte[] bytes = common(file, MAX_XLSX_BYTES, "5 MB", ".xlsx", "Sono supportati solo file .xlsx");
        if (!startsWith(bytes, ZIP_MAGIC)) {
            throw new IllegalArgumentException("Sono supportati solo file .xlsx");
        }
        scan(bytes, "xlsx");
        return bytes;
    }

    private static byte[] common(MultipartFile file, long maxBytes, String limit, String extension,
                                 String wrongType) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Il file è vuoto");
        }
        if (file.getSize() > maxBytes) {
            throw new IllegalArgumentException("Il file supera il limite di " + limit);
        }
        String name = file.getOriginalFilename();
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(extension)) {
            throw new IllegalArgumentException(wrongType);
        }
        byte[] bytes = file.getBytes();
        // The declared size is the client's word: the bytes are what counts.
        if (bytes.length == 0) {
            throw new IllegalArgumentException("Il file è vuoto");
        }
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException("Il file supera il limite di " + limit);
        }
        return bytes;
    }

    private void scan(byte[] bytes, String kind) {
        Optional<String> signature = scanner.scan(bytes);
        if (signature.isPresent()) {
            securityEvents.recordEvent(SecurityEvents.Type.UNSAFE_UPLOAD, kind + " malware: " + signature.get());
            throw new UnsafeFileException("Il file è stato rifiutato dall'antivirus");
        }
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** The first non-blank character, after an optional UTF-8 byte order mark, is "<". */
    private static boolean looksLikeXml(byte[] bytes) {
        int i = startsWith(bytes, new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}) ? 3 : 0;
        int end = Math.min(bytes.length, XML_SNIFF);
        while (i < end && (bytes[i] == ' ' || bytes[i] == '\t' || bytes[i] == '\r' || bytes[i] == '\n')) {
            i++;
        }
        return i < end && bytes[i] == '<';
    }
}
