/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.ElectronicInvoiceDTO;
import com.donatodev.bcm_backend.dto.FatturaPaInvoiceData;
import com.donatodev.bcm_backend.dto.InvoiceBatchItemDTO;
import com.donatodev.bcm_backend.dto.InvoiceBatchStatus;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.FinancialValues;
import com.donatodev.bcm_backend.exception.UnsafeFileException;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.FinancialValuesRepository;
import com.donatodev.bcm_backend.upload.UploadChecks;
import com.donatodev.bcm_backend.upload.UploadChecks.BatchFile;
import static org.mockito.Mockito.mock;
import java.time.Month;

@ExtendWith(MockitoExtension.class)
@DisplayName("InvoiceBatchService: which contract an invoice goes in, and when BCM lets the user choose")
class InvoiceBatchServiceTest {

    private static final UUID ORG = uid(1);
    private static final LocalDate MARCH_15 = LocalDate.of(2026, Month.MARCH, 15);

    @Mock private UploadChecks uploadChecks;
    @Mock private FatturaPaXmlParserService parser;
    @Mock private ElectronicInvoiceService invoiceService;
    @Mock private CounterpartiesRepository counterpartiesRepository;
    @Mock private ContractsRepository contractsRepository;
    @Mock private FinancialValuesRepository financialValuesRepository;
    @Mock private ContractAccessGuard contractAccessGuard;
    @InjectMocks private InvoiceBatchService service;

    private final BatchFile file = new BatchFile("IT01234567890_00001.xml", new byte[] {1});
    private final byte[] xml = {2};
    private final Counterparty nuvola = Counterparty.builder().id(uid(5)).name("Nuvola").vatNumber("IT07824150960").build();

    @BeforeEach
    void setUp() throws Exception {
        TenantContext.set(ORG);
        when(uploadChecks.invoiceBatch(anyList())).thenReturn(List.of(file));
        when(counterpartiesRepository.findAllByOrganizationId(ORG)).thenReturn(List.of(nuvola));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private void invoice(String vat, String taxable) {
        when(uploadChecks.fatturaPaContent(file.name(), file.bytes())).thenReturn(xml);
        when(parser.parse(xml)).thenReturn(new FatturaPaInvoiceData("Nuvola", vat, "TD01", "FT-1", MARCH_15,
                new BigDecimal("122.00"), "EUR", List.of(), null, null, null, new BigDecimal(taxable), null, null));
    }

    private static Contracts contract(long id, String number) {
        return Contracts.builder().id(uid(id)).contractNumber(number).status(ContractStatus.ACTIVE)
                .startDate(LocalDate.of(2026, Month.JANUARY, 1)).endDate(LocalDate.of(2026, Month.DECEMBER, 31)).build();
    }

    private static FinancialValues expected(int month, double amount) {
        FinancialValues value = new FinancialValues();
        value.setYear(2026);
        value.setMonth(month);
        value.setFinancialAmount(amount);
        return value;
    }

    private InvoiceBatchItemDTO only() throws Exception {
        List<InvoiceBatchItemDTO> report = service.upload(List.of());
        assertThat(report).hasSize(1);
        return report.get(0);
    }

    @Test
    @DisplayName("several contracts with the supplier: the one expecting this amount this month wins")
    void theMonthsAmountDecides() throws Exception {
        invoice("07824150960", "100.00");
        Contracts cloud = contract(10, "CLOUD");
        Contracts backup = contract(11, "BACKUP");
        when(contractsRepository.findByCounterparty_IdAndOrganization_Id(uid(5), ORG)).thenReturn(List.of(cloud, backup));
        when(financialValuesRepository.findByContractId(uid(10))).thenReturn(List.of(expected(3, 100.0)));
        when(financialValuesRepository.findByContractId(uid(11))).thenReturn(List.of(expected(3, 40.0)));
        ElectronicInvoiceDTO stored = mock(ElectronicInvoiceDTO.class);
        when(invoiceService.storeCheckedInvoice(eq(uid(10)), eq(file.name()), eq(xml), any())).thenReturn(stored);

        InvoiceBatchItemDTO item = only();

        assertThat(item.status()).isEqualTo(InvoiceBatchStatus.ASSIGNED);
        assertThat(item.contractNumber()).isEqualTo("CLOUD");
    }

    @Test
    @DisplayName("several contracts and nothing to tell them apart: the user chooses, nothing is stored")
    void neverGuesses() throws Exception {
        invoice("IT07824150960", "100.00");
        when(contractsRepository.findByCounterparty_IdAndOrganization_Id(uid(5), ORG))
                .thenReturn(List.of(contract(10, "CLOUD"), contract(11, "BACKUP")));
        when(financialValuesRepository.findByContractId(any())).thenReturn(List.of(expected(3, 100.0)));

        InvoiceBatchItemDTO item = only();

        assertThat(item.status()).isEqualTo(InvoiceBatchStatus.AMBIGUOUS);
        assertThat(item.message()).contains("Più contratti con Nuvola");
        assertThat(item.counterpartyId()).isEqualTo(uid(5));
        verify(invoiceService, never()).storeCheckedInvoice(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a supplier BCM does not know: said, with its VAT number")
    void unknownSupplier() throws Exception {
        invoice("IT99999999999", "100.00");

        InvoiceBatchItemDTO item = only();

        assertThat(item.status()).isEqualTo(InvoiceBatchStatus.NO_CONTRACT);
        assertThat(item.message()).contains("IT99999999999");
    }

    @Test
    @DisplayName("a cancelled contract, or one of a colleague, is never chosen")
    void skipsCancelledAndColleagues() throws Exception {
        invoice("IT07824150960", "100.00");
        when(contractAccessGuard.managerScope()).thenReturn(uid(31));
        Contracts cancelled = contract(10, "OLD");
        cancelled.setStatus(ContractStatus.CANCELLED);
        when(contractsRepository.findByCounterparty_IdAndOrganization_Id(uid(5), ORG)).thenReturn(List.of(cancelled, contract(11, "ANNA")));

        InvoiceBatchItemDTO item = only();

        assertThat(item.status()).isEqualTo(InvoiceBatchStatus.NO_CONTRACT);
        assertThat(item.message()).contains("assegnato a te");
    }

    @Test
    @DisplayName("an invoice refused by the antivirus or unreadable is reported, and the batch goes on")
    void reportsUnsafeAndUnreadable() throws Exception {
        when(uploadChecks.fatturaPaContent(file.name(), file.bytes())).thenThrow(new UnsafeFileException("virus"));
        assertThat(only().status()).isEqualTo(InvoiceBatchStatus.REFUSED);

        org.mockito.Mockito.reset(uploadChecks);
        when(uploadChecks.invoiceBatch(anyList())).thenReturn(List.of(file));
        when(uploadChecks.fatturaPaContent(file.name(), file.bytes())).thenThrow(new IllegalArgumentException("Il file non è una FatturaPA"));
        InvoiceBatchItemDTO item = only();
        assertThat(item.status()).isEqualTo(InvoiceBatchStatus.UNREADABLE);
        assertThat(item.message()).isEqualTo("Il file non è una FatturaPA");
    }
}
