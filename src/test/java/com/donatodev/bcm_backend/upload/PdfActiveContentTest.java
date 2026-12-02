/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.upload;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PdfActiveContentTest {

    @Test
    @DisplayName("a reference to an object the file does not have is skipped, not followed")
    void danglingReferenceIsSkipped() throws Exception {
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.getDocument().getTrailer().setItem(COSName.getPDFName("Dangling"), new COSObject((COSBase) null));

            assertThat(PdfActiveContent.find(document)).isEmpty();
        }
    }
}
