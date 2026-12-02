/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.donatodev.bcm_backend.support.SignedXml;

@DisplayName("SignedInvoices: the XML inside a signed FatturaPA (.xml.p7m)")
class SignedInvoicesTest {

    private static final byte[] XML =
            "<?xml version=\"1.0\"?><p:FatturaElettronica versione=\"FPR12\"/>".getBytes(StandardCharsets.UTF_8);

    @Test
    @DisplayName("takes the XML out of a binary .p7m")
    void unwrapsBinary() throws Exception {
        assertThat(SignedInvoices.unwrap(SignedXml.p7m(XML, true), 1_000_000)).isEqualTo(XML);
    }

    @Test
    @DisplayName("takes the XML out of a .p7m saved as Base64 text, line breaks included")
    void unwrapsBase64() throws Exception {
        byte[] base64 = Base64.getMimeEncoder().encode(SignedXml.p7m(XML, true));

        assertThat(SignedInvoices.unwrap(base64, 1_000_000)).isEqualTo(XML);
    }

    @Test
    @DisplayName("says plainly when the signature does not carry the invoice (detached)")
    void refusesDetached() throws Exception {
        byte[] detached = SignedXml.p7m(XML, false);

        assertThatThrownBy(() -> SignedInvoices.unwrap(detached, 1_000_000)).hasMessage(SignedInvoices.UNREADABLE);
    }

    @Test
    @DisplayName("refuses a broken or fake .p7m with one plain sentence, never the library's words")
    void refusesGarbage() {
        byte[] notSigned = "questo non è un file firmato".getBytes(StandardCharsets.UTF_8);
        byte[] truncatedDer = {0x30, (byte) 0x82, 0x10, 0x00, 0x06};

        assertThatThrownBy(() -> SignedInvoices.unwrap(notSigned, 1_000_000)).hasMessage(SignedInvoices.UNREADABLE);
        assertThatThrownBy(() -> SignedInvoices.unwrap(truncatedDer, 1_000_000)).hasMessage(SignedInvoices.UNREADABLE);
        assertThatThrownBy(() -> SignedInvoices.unwrap(new byte[0], 1_000_000)).hasMessage(SignedInvoices.UNREADABLE);
    }

    @Test
    @DisplayName("refuses an invoice inside larger than a plain XML may be")
    void refusesTooLarge() throws Exception {
        byte[] p7m = SignedXml.p7m(XML, true);

        assertThatThrownBy(() -> SignedInvoices.unwrap(p7m, 10))
                .hasMessage("La fattura dentro il file firmato è troppo grande");
    }

    @Test
    @DisplayName("a signed file whose invoice is empty is as unreadable as a broken one")
    void refusesEmptyContent() throws Exception {
        byte[] empty = SignedXml.p7m(new byte[0], true);

        assertThatThrownBy(() -> SignedInvoices.unwrap(empty, 1_000_000)).hasMessage(SignedInvoices.UNREADABLE);
    }
}
