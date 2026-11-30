/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A signed invoice is stored under the name of the XML inside it")
class SignedInvoiceFileNameTest {

    @Test
    void dropsTheSignatureExtensionOnly() {
        assertThat(ElectronicInvoiceService.withoutSignedExtension("IT01234567890_00001.xml.p7m")).isEqualTo("IT01234567890_00001.xml");
        assertThat(ElectronicInvoiceService.withoutSignedExtension("FATTURA.XML.P7M")).isEqualTo("FATTURA.XML");
        assertThat(ElectronicInvoiceService.withoutSignedExtension("fattura.xml")).isEqualTo("fattura.xml");
        assertThat(ElectronicInvoiceService.withoutSignedExtension(null)).isNull();
    }
}
