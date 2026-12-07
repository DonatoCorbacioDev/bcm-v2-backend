package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.InvoiceIbanRow;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;

/** A supplier with no verified IBAN whose invoices ask for different ones must be checked before the first payment. */
@ExtendWith(MockitoExtension.class)
class IbanCheckTest {

    private static final UUID ORG = uid(1);
    private static final String IBAN_A = "IT60X0542811101000000123456";
    private static final String IBAN_B = "IT90X0306909606100000063524";

    @Mock private ElectronicInvoiceRepository invoiceRepository;

    private IbanCheck check;

    @BeforeEach
    void setUp() {
        TenantContext.set(ORG);
        check = new IbanCheck(invoiceRepository);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("finds the suppliers whose transfers ask for two IBANs; spaces, case and RiBa do not count")
    void suppliersWithDifferentIbans() {
        when(invoiceRepository.findIbansOfUnverifiedSuppliers(ORG)).thenReturn(List.of(
                new InvoiceIbanRow(uid(10), IBAN_A, "MP05"),
                new InvoiceIbanRow(uid(10), IBAN_B, null),
                // Same IBAN written loosely: one account, not two.
                new InvoiceIbanRow(uid(11), IBAN_A, "MP05"),
                new InvoiceIbanRow(uid(11), "it60 x054 2811 1010 0000 0123 456", ""),
                // RiBa: the supplier collects, no money goes to that IBAN.
                new InvoiceIbanRow(uid(12), IBAN_A, "MP05"),
                new InvoiceIbanRow(uid(12), IBAN_B, "MP12")));

        assertEquals(Set.of(uid(10)), check.suppliersWithDifferentIbans(ORG));
    }

    @Test
    @DisplayName("for one supplier: different IBANs only while none is verified")
    void oneSupplier() {
        Counterparty unverified = Counterparty.builder().id(uid(10)).build();
        when(invoiceRepository.findIbansOfSupplier(ORG, uid(10))).thenReturn(List.of(
                new InvoiceIbanRow(uid(10), IBAN_A, "MP05"), new InvoiceIbanRow(uid(10), IBAN_B, "MP05")));

        assertTrue(check.hasDifferentIbans(unverified));
    }

    @Test
    @DisplayName("one IBAN, however written, is no conflict")
    void oneIbanIsNoConflict() {
        Counterparty unverified = Counterparty.builder().id(uid(10)).build();
        when(invoiceRepository.findIbansOfSupplier(ORG, uid(10))).thenReturn(List.of(
                new InvoiceIbanRow(uid(10), IBAN_A, "MP05"),
                new InvoiceIbanRow(uid(10), "it60x0542811101000000123456", null),
                new InvoiceIbanRow(uid(10), IBAN_B, "MP19")));

        assertFalse(check.hasDifferentIbans(unverified));
    }

    @Test
    @DisplayName("a verified IBAN, or no supplier, needs no query: the verified one decides")
    void verifiedOrMissingSupplier() {
        assertFalse(check.hasDifferentIbans(Counterparty.builder().id(uid(10)).verifiedIban(IBAN_A).build()));
        assertFalse(check.hasDifferentIbans(null));
        verifyNoInteractions(invoiceRepository);
    }
}
