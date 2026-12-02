/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.upload;

import java.util.Base64;

import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSTypedData;

/**
 * The XML inside a signed FatturaPA invoice (".xml.p7m"): a CAdES / PKCS#7
 * envelope around the invoice, as suppliers' invoices often arrive from the
 * Sistema di Interscambio, the Cassetto fiscale or an accountant. The envelope
 * comes either as binary DER or as Base64 text.
 *
 * <p>Only the content is taken out. The signature is not verified: BCM reads
 * the invoice's data, it is not a legal archive (conservazione), and the
 * original stays with the SdI.
 */
public final class SignedInvoices {

    static final String UNREADABLE = "La fattura firmata (.p7m) non è leggibile: prova a caricare l'XML";

    private SignedInvoices() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * The XML signed inside {@code p7m}.
     *
     * @param maxBytes the largest content accepted, as for a plain XML upload
     * @throws IllegalArgumentException when it is not a signed file with content, or the content is too large
     */
    public static byte[] unwrap(byte[] p7m, int maxBytes) {
        byte[] xml = null;
        try {
            CMSTypedData content = new CMSSignedData(der(p7m)).getSignedContent();
            // No content: a detached signature, the invoice is not in the file.
            // Parsed from bytes, the content is always a byte array; a wrong type would end below as unreadable.
            if (content != null) {
                xml = (byte[]) content.getContent();
            }
        } catch (CMSException | RuntimeException e) {
            // Whatever the library says about a broken file, the user reads one plain sentence.
            throw new IllegalArgumentException(UNREADABLE, e);
        }
        if (xml == null || xml.length == 0) {
            throw new IllegalArgumentException(UNREADABLE);
        }
        if (xml.length > maxBytes) {
            throw new IllegalArgumentException("La fattura dentro il file firmato è troppo grande");
        }
        return xml;
    }

    /** Binary DER as it is (it starts with an ASN.1 SEQUENCE, 0x30); Base64 text decoded. */
    private static byte[] der(byte[] bytes) {
        return bytes.length > 0 && bytes[0] == 0x30 ? bytes : Base64.getMimeDecoder().decode(bytes);
    }
}
