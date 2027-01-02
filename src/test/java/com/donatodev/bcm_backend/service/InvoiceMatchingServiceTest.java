package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;

import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.entity.FinancialValues;
import com.donatodev.bcm_backend.entity.InvoiceMatchStatus;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.exception.FinancialValueNotFoundException;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.repository.FinancialValuesRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

@ExtendWith(MockitoExtension.class)
class InvoiceMatchingServiceTest {

    @Mock private ElectronicInvoiceRepository invoiceRepository;
    @Mock private FinancialValuesRepository financialValuesRepository;
    @Mock private UsersRepository usersRepository;

    private InvoiceMatchingService invoiceMatchingService;

    private static final UUID CONTRACT_ID = uid(1);
    private static final UUID TENANT = uid(1);

    @BeforeEach
    void setup() {
        TenantContext.set(TENANT);
        invoiceMatchingService = new InvoiceMatchingService(invoiceRepository, financialValuesRepository, usersRepository);
        // Unstubbed by default in most tests: no invoice is already CONFIRMED against any candidate.
        lenientNoOtherConfirmedMatch();
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private void lenientNoOtherConfirmedMatch() {
        lenient()
                .when(invoiceRepository.findByMatchedFinancialValue_IdAndMatchStatus(any(UUID.class), any()))
                .thenReturn(Optional.empty());
    }

    private Counterparty counterparty() {
        Counterparty c = new Counterparty();
        c.setId(uid(50));
        c.setName("Vertice Legal S.r.l.");
        c.setType(CounterpartyType.CUSTOMER);
        c.setVatNumber("IT12345678901");
        return c;
    }

    private Contracts contract(Counterparty counterparty) {
        Contracts c = new Contracts();
        c.setId(CONTRACT_ID);
        c.setCounterparty(counterparty);
        return c;
    }

    private ElectronicInvoice invoice(Contracts contract, String supplierName, String supplierVat,
                                       BigDecimal totalAmount, LocalDate invoiceDate) {
        ElectronicInvoice invoice = new ElectronicInvoice();
        invoice.setId(uid(10));
        invoice.setContract(contract);
        invoice.setSupplierName(supplierName);
        invoice.setSupplierVatNumber(supplierVat);
        invoice.setTotalAmount(totalAmount);
        invoice.setInvoiceDate(invoiceDate);
        invoice.setMatchStatus(InvoiceMatchStatus.UNMATCHED);
        return invoice;
    }

    private FinancialValues financialValue(UUID id, Contracts contract, int month, int year, double amount) {
        FinancialValues fv = new FinancialValues();
        fv.setId(id);
        fv.setContract(contract);
        fv.setMonth(month);
        fv.setYear(year);
        fv.setFinancialAmount(amount);
        return fv;
    }

    static Stream<Arguments> vatOrNameMatchScenarios() {
        return Stream.of(
                Arguments.of("name formatting differs (S.r.l. vs Srl), invoice has no VAT",
                        null, "VERTICE LEGAL SRL", null),
                Arguments.of("only the invoice carries a VAT number",
                        null, "Vertice Legal S.r.l.", "IT12345678901"),
                Arguments.of("only the counterparty carries a VAT number: falls back to the name",
                        "IT12345678901", "Vertice Legal S.r.l.", null),
                Arguments.of("a blank invoice VAT is treated as missing",
                        null, "Vertice Legal S.r.l.", "   "),
                Arguments.of("a VAT number without a 2-letter country prefix is compared unchanged",
                        "12345678901", "Vertice Legal S.r.l.", "12345678901"),
                Arguments.of("invoice name is a substring of the counterparty name",
                        null, "Legal", null),
                Arguments.of("counterparty name is a (non-equal) substring of the invoice name",
                        null, "Gruppo Vertice Legal S.r.l. Holding", null));
    }

    @Nested
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @DisplayName("computeSuggestion")
    @SuppressWarnings("unused")
    class ComputeSuggestion {

        @Test
        @Order(1)
        @DisplayName("exact amount, same month → SUGGESTED with confidence 1.0")
        void suggestsExactMatch() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(candidate, invoice.getMatchedFinancialValue());
            assertEquals(1.0, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(101)
        @DisplayName("compares the taxable amount: 610 € with 22% VAT matches a 500 € instalment fully")
        void comparesTaxableAmount() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("610.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setTaxableAmount(new BigDecimal("500.00"));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 500.0);
            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(1.0, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(102)
        @DisplayName("credit note: -80 € against an expected -100 € in the same month scores 0.88, never above 1")
        void creditNoteScoresWithinRange() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("-97.60"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setTaxableAmount(new BigDecimal("-80.00"));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, -100.0);
            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            // 0.6 * (1 - 20/100) + 0.4 * 1.0: before the fix the amount part was 1.2, so 1.12.
            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(0.88, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(103)
        @DisplayName("a credit note never matches a positive expected value on the amount")
        void creditNoteDoesNotMatchPositiveAmount() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("-100.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 100.0);
            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            // Only the date counts (0.4): the same month, right at the threshold, with no amount share.
            assertEquals(0.4, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(2)
        @DisplayName("exact amount, one month apart → SUGGESTED with confidence 0.84")
        void suggestsWithOneMonthOffset() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.FEBRUARY, 5));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(0.84, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(3)
        @DisplayName("amount far off and date far apart → below threshold → UNMATCHED")
        void unmatchedWhenScoreTooLow() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("500.00"), LocalDate.of(2026, Month.JULY, 5));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.UNMATCHED, invoice.getMatchStatus());
            assertNull(invoice.getMatchedFinancialValue());
            assertNull(invoice.getMatchConfidence());
        }

        @Test
        @Order(102)
        @DisplayName("amount 10% off in the same month → SUGGESTED with confidence 0.94 (0.6 × 0.9 + 0.4)")
        void scoresAPartialAmountMatchProportionally() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("13500.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(0.94, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(103)
        @DisplayName("a recompute that falls below the threshold clears the earlier suggestion")
        void clearsAnEarlierSuggestionWhenTheScoreDrops() {
            Contracts contract = contract(counterparty());
            FinancialValues earlier = financialValue(uid(101), contract, 7, 2026, 500.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("500.00"), LocalDate.of(2026, Month.JULY, 5));
            invoice.setMatchStatus(InvoiceMatchStatus.SUGGESTED);
            invoice.setMatchedFinancialValue(earlier);
            invoice.setMatchConfidence(0.9);
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.UNMATCHED, invoice.getMatchStatus());
            assertNull(invoice.getMatchedFinancialValue());
            assertNull(invoice.getMatchConfidence());
        }

        @Test
        @Order(105)
        @DisplayName("two instalments with the same score → the first one listed is suggested")
        void keepsTheFirstCandidateOnATie() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues first = financialValue(uid(100), contract, 1, 2026, 15000.0);
            FinancialValues second = financialValue(uid(101), contract, 1, 2026, 15000.0);
            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(first, second));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(first, invoice.getMatchedFinancialValue());
        }

        @Test
        @Order(104)
        @DisplayName("a recompute that finds another supplier clears the earlier suggestion")
        void clearsAnEarlierSuggestionOnCounterpartyMismatch() {
            Contracts contract = contract(counterparty());
            FinancialValues earlier = financialValue(uid(100), contract, 1, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Totalmente Diversa S.p.A.", "IT99999999999",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setMatchStatus(InvoiceMatchStatus.SUGGESTED);
            invoice.setMatchedFinancialValue(earlier);
            invoice.setMatchConfidence(1.0);

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.COUNTERPARTY_MISMATCH, invoice.getMatchStatus());
            assertNull(invoice.getMatchedFinancialValue());
            assertNull(invoice.getMatchConfidence());
        }

        @Test
        @Order(4)
        @DisplayName("supplier VAT and name both mismatch the counterparty → COUNTERPARTY_MISMATCH, no scoring attempted")
        void flagsCounterpartyMismatch() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Totalmente Diversa S.p.A.", "IT99999999999",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.COUNTERPARTY_MISMATCH, invoice.getMatchStatus());
            assertNull(invoice.getMatchedFinancialValue());
            verifyNoInteractions(financialValuesRepository);
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @Order(5)
        @MethodSource("com.donatodev.bcm_backend.service.InvoiceMatchingServiceTest#vatOrNameMatchScenarios")
        @DisplayName("matches on VAT or name despite formatting/prefix/substring differences")
        void matchesDespiteVatOrNameVariation(String scenario, String counterpartyVat,
                                               String invoiceSupplierName, String invoiceSupplierVat) {
            Counterparty cp = counterparty();
            cp.setVatNumber(counterpartyVat);
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, invoiceSupplierName, invoiceSupplierVat,
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
        }

        @Test
        @Order(6)
        @DisplayName("skips a candidate already CONFIRMED to a different invoice")
        void skipsRowsConfirmedElsewhere() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues takenCandidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            FinancialValues freeCandidate = financialValue(uid(101), contract, 2, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID))
                    .thenReturn(List.of(takenCandidate, freeCandidate));

            ElectronicInvoice otherInvoice = new ElectronicInvoice();
            otherInvoice.setId(uid(999));
            when(invoiceRepository.findByMatchedFinancialValue_IdAndMatchStatus(uid(100), InvoiceMatchStatus.CONFIRMED))
                    .thenReturn(Optional.of(otherInvoice));
            when(invoiceRepository.findByMatchedFinancialValue_IdAndMatchStatus(uid(101), InvoiceMatchStatus.CONFIRMED))
                    .thenReturn(Optional.empty());

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(freeCandidate, invoice.getMatchedFinancialValue());
        }

        @Test
        @Order(7)
        @DisplayName("no-op when the invoice is already CONFIRMED")
        void noOpWhenAlreadyConfirmed() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setMatchStatus(InvoiceMatchStatus.CONFIRMED);

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.CONFIRMED, invoice.getMatchStatus());
            verifyNoInteractions(financialValuesRepository);
        }

        @Test
        @Order(8)
        @DisplayName("no-op when the invoice is already REJECTED")
        void noOpWhenAlreadyRejected() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setMatchStatus(InvoiceMatchStatus.REJECTED);

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.REJECTED, invoice.getMatchStatus());
            verifyNoInteractions(financialValuesRepository);
        }

        @Test
        @Order(9)
        @DisplayName("flags mismatch when the contract has no counterparty at all")
        void flagsMismatchWhenCounterpartyIsNull() {
            Contracts contract = contract(null);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.COUNTERPARTY_MISMATCH, invoice.getMatchStatus());
            verifyNoInteractions(financialValuesRepository);
        }

        @Test
        @Order(10)
        @DisplayName("keeps the first, higher-scoring candidate when a later one scores lower")
        void keepsBestCandidateWhenLaterOneScoresLower() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues bestCandidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            FinancialValues worseCandidate = financialValue(uid(101), contract, 3, 2026, 5000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID))
                    .thenReturn(List.of(bestCandidate, worseCandidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(bestCandidate, invoice.getMatchedFinancialValue());
        }

        @Test
        @Order(11)
        @DisplayName("UNMATCHED when the contract has no financial-value candidates at all")
        void unmatchedWhenNoCandidatesExist() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of());

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.UNMATCHED, invoice.getMatchStatus());
            assertNull(invoice.getMatchedFinancialValue());
        }

        @Test
        @Order(12)
        @DisplayName("does not skip a candidate whose only CONFIRMED match is this same invoice")
        void ignoresCandidateAlreadyConfirmedToSelf() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setId(uid(10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));
            when(invoiceRepository.findByMatchedFinancialValue_IdAndMatchStatus(uid(100), InvoiceMatchStatus.CONFIRMED))
                    .thenReturn(Optional.of(invoice));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(candidate, invoice.getMatchedFinancialValue());
        }

        @Test
        @Order(16)
        @DisplayName("a null invoice supplier name normalizes to empty and is treated as a mismatch")
        void treatsNullInvoiceSupplierNameAsMismatch() {
            Counterparty cp = counterparty();
            cp.setVatNumber(null);
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, null, null,
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.COUNTERPARTY_MISMATCH, invoice.getMatchStatus());
        }

        @Test
        @Order(17)
        @DisplayName("a counterparty name with no alphanumeric characters normalizes to empty and is treated as a mismatch")
        void treatsSymbolOnlyCounterpartyNameAsMismatch() {
            Counterparty cp = counterparty();
            cp.setVatNumber(null);
            cp.setName("!!!");
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Some Real Name", null,
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.COUNTERPARTY_MISMATCH, invoice.getMatchStatus());
        }

        @Test
        @Order(24)
        @DisplayName("flags mismatch on name comparison alone when neither VAT is present and neither name contains the other")
        void flagsCounterpartyMismatchOnNameComparisonAlone() {
            Counterparty cp = counterparty();
            cp.setVatNumber(null);
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Completely Different Name", null,
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.COUNTERPARTY_MISMATCH, invoice.getMatchStatus());
            verifyNoInteractions(financialValuesRepository);
        }

        @Test
        @Order(19)
        @DisplayName("a null invoice amount scores 0 on the amount component")
        void treatsNullInvoiceAmountAsZeroAmountScore() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    null, LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(0.4, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(20)
        @DisplayName("a candidate with a zero financial amount scores 0 on the amount component")
        void treatsZeroFinancialAmountAsZeroAmountScore() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("1000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 0.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(0.4, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(21)
        @DisplayName("a null invoice date scores 0 on the date component")
        void treatsNullInvoiceDateAsZeroDateScore() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), null);
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(0.6, invoice.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(22)
        @DisplayName("an invoice date two months from the candidate's slot scores 0.3 on the date component")
        void scoresTwoMonthsApartAsPartialDateMatch() {
            Counterparty cp = counterparty();
            Contracts contract = contract(cp);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.MARCH, 10));
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);

            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));

            invoiceMatchingService.computeSuggestion(invoice);

            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(0.72, invoice.getMatchConfidence(), 0.0001);
        }
    }

    @Nested
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @DisplayName("confirmMatch")
    @SuppressWarnings("unused")
    class ConfirmMatch {

        @Test
        @Order(1)
        @DisplayName("confirms the already-suggested candidate when no override is given")
        void confirmsSuggested() {
            Contracts contract = contract(counterparty());
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setMatchStatus(InvoiceMatchStatus.SUGGESTED);
            invoice.setMatchedFinancialValue(candidate);
            invoice.setMatchConfidence(1.0);
            when(financialValuesRepository.findByIdAndOrganizationId(uid(100), TENANT)).thenReturn(Optional.of(candidate));

            Users user = new Users();
            user.setUsername("admin");
            when(usersRepository.findByUsername("admin")).thenReturn(Optional.of(user));
            when(invoiceRepository.save(any(ElectronicInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

            ElectronicInvoice result = invoiceMatchingService.confirmMatch(invoice, null, "admin");

            assertEquals(InvoiceMatchStatus.CONFIRMED, result.getMatchStatus());
            assertEquals(candidate, result.getMatchedFinancialValue());
            assertEquals(user, result.getMatchedByUser());
        }

        @Test
        @Order(2)
        @DisplayName("manual override picks a different financial value than the one suggested")
        void confirmsManualOverride() {
            Contracts contract = contract(counterparty());
            FinancialValues suggested = financialValue(uid(100), contract, 1, 2026, 15000.0);
            FinancialValues override = financialValue(uid(101), contract, 2, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setMatchStatus(InvoiceMatchStatus.SUGGESTED);
            invoice.setMatchedFinancialValue(suggested);

            when(financialValuesRepository.findByIdAndOrganizationId(uid(101), TENANT)).thenReturn(Optional.of(override));
            when(usersRepository.findByUsername("admin")).thenReturn(Optional.of(new Users()));
            when(invoiceRepository.save(any(ElectronicInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

            ElectronicInvoice result = invoiceMatchingService.confirmMatch(invoice, uid(101), "admin");

            assertEquals(override, result.getMatchedFinancialValue());
            // No score was ever computed for this row: a person chose it, so it counts as certain.
            assertEquals(1.0, result.getMatchConfidence(), 0.0001);
        }

        @Test
        @Order(3)
        @DisplayName("throws when there is nothing to confirm and no override is given")
        void throwsWhenNoCandidate() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            assertThrows(IllegalArgumentException.class,
                    () -> invoiceMatchingService.confirmMatch(invoice, null, "admin"));
        }

        @Test
        @Order(4)
        @DisplayName("throws when the override belongs to a different contract")
        void throwsWhenOverrideBelongsToDifferentContract() {
            Contracts contract = contract(counterparty());
            Contracts otherContract = new Contracts();
            otherContract.setId(uid(999));
            FinancialValues foreign = financialValue(uid(200), otherContract, 1, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            when(financialValuesRepository.findByIdAndOrganizationId(uid(200), TENANT)).thenReturn(Optional.of(foreign));

            UUID id200 = uid(200);
            assertThrows(IllegalArgumentException.class,
                    () -> invoiceMatchingService.confirmMatch(invoice, id200, "admin"));
        }

        @Test
        @Order(5)
        @DisplayName("throws when another invoice is already CONFIRMED against the same row")
        void throwsOnDoubleConfirmation() {
            Contracts contract = contract(counterparty());
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setId(uid(10));
            invoice.setMatchedFinancialValue(candidate);
            when(financialValuesRepository.findByIdAndOrganizationId(uid(100), TENANT)).thenReturn(Optional.of(candidate));

            ElectronicInvoice otherInvoice = new ElectronicInvoice();
            otherInvoice.setId(uid(20));
            when(invoiceRepository.findByMatchedFinancialValue_IdAndMatchStatus(uid(100), InvoiceMatchStatus.CONFIRMED))
                    .thenReturn(Optional.of(otherInvoice));

            assertThrows(IllegalArgumentException.class,
                    () -> invoiceMatchingService.confirmMatch(invoice, null, "admin"));
        }

        @Test
        @Order(6)
        @DisplayName("allows re-confirming the same invoice against the row it already owns")
        void allowsReconfirmingOwnRow() {
            Contracts contract = contract(counterparty());
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setId(uid(10));
            invoice.setMatchedFinancialValue(candidate);
            when(financialValuesRepository.findByIdAndOrganizationId(uid(100), TENANT)).thenReturn(Optional.of(candidate));

            when(invoiceRepository.findByMatchedFinancialValue_IdAndMatchStatus(uid(100), InvoiceMatchStatus.CONFIRMED))
                    .thenReturn(Optional.of(invoice));
            when(usersRepository.findByUsername("admin")).thenReturn(Optional.of(new Users()));
            when(invoiceRepository.save(any(ElectronicInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

            ElectronicInvoice result = invoiceMatchingService.confirmMatch(invoice, null, "admin");

            assertEquals(InvoiceMatchStatus.CONFIRMED, result.getMatchStatus());
        }

        @Test
        @Order(7)
        @DisplayName("throws when the manual override financial value id does not exist")
        void throwsWhenManualOverrideFinancialValueNotFound() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            when(financialValuesRepository.findByIdAndOrganizationId(uid(999), TENANT)).thenReturn(Optional.empty());

            UUID id999 = uid(999);
            assertThrows(FinancialValueNotFoundException.class,
                    () -> invoiceMatchingService.confirmMatch(invoice, id999, "admin"));
            verifyNoInteractions(invoiceRepository, usersRepository);
        }

        @Test
        void rejectsSuggestedValueOutsideTenantBeforeReadingOtherInvoices() {
            Contracts contract = contract(counterparty());
            ElectronicInvoice invoice = invoice(contract, "Supplier", "IT12345678901",
                    BigDecimal.TEN, LocalDate.of(2026, Month.JANUARY, 10));
            FinancialValues candidate = financialValue(uid(999), contract, 1, 2026, 10);
            invoice.setMatchedFinancialValue(candidate);
            invoice.setMatchStatus(InvoiceMatchStatus.SUGGESTED);

            assertThrows(FinancialValueNotFoundException.class,
                    () -> invoiceMatchingService.confirmMatch(invoice, null, "admin"));

            verify(financialValuesRepository).findByIdAndOrganizationId(uid(999), TENANT);
            verifyNoInteractions(invoiceRepository, usersRepository);
            assertEquals(InvoiceMatchStatus.SUGGESTED, invoice.getMatchStatus());
            assertEquals(candidate, invoice.getMatchedFinancialValue());
            assertNull(invoice.getMatchedAt());
        }

        @Test
        void refusesMissingTenantBeforeLookingUpFinancialValues() {
            TenantContext.clear();
            ElectronicInvoice invoice = new ElectronicInvoice();

            UUID id999 = uid(999);
            assertThrows(com.donatodev.bcm_backend.exception.MissingTenantException.class,
                    () -> invoiceMatchingService.confirmMatch(invoice, id999, "admin"));

            verifyNoInteractions(financialValuesRepository, invoiceRepository, usersRepository);
        }
    }

    @Nested
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @DisplayName("rejectMatch")
    @SuppressWarnings("unused")
    class RejectMatch {

        @Test
        @Order(1)
        @DisplayName("clears the candidate and marks the invoice REJECTED")
        void rejectsAndClears() {
            Contracts contract = contract(counterparty());
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));
            invoice.setMatchStatus(InvoiceMatchStatus.SUGGESTED);
            invoice.setMatchedFinancialValue(candidate);
            invoice.setMatchConfidence(0.9);
            invoice.setMatchedAt(Instant.parse("2026-01-12T09:00:00Z"));
            invoice.setMatchedByUser(new Users());

            when(invoiceRepository.save(any(ElectronicInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

            ElectronicInvoice result = invoiceMatchingService.rejectMatch(invoice);

            assertEquals(InvoiceMatchStatus.REJECTED, result.getMatchStatus());
            assertNull(result.getMatchedFinancialValue());
            assertNull(result.getMatchConfidence());
            assertNull(result.getMatchedAt());
            assertNull(result.getMatchedByUser());
        }
    }

    @Nested
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @DisplayName("recomputeForContract")
    @SuppressWarnings("unused")
    class RecomputeForContract {

        @Test
        @Order(1)
        @DisplayName("only queries invoices in UNMATCHED/SUGGESTED/COUNTERPARTY_MISMATCH — never CONFIRMED/REJECTED")
        void queriesOnlyReconsiderableStatuses() {
            when(invoiceRepository.findByContractIdAndMatchStatusIn(any(UUID.class), any())).thenReturn(List.of());
            when(invoiceRepository.saveAll(any())).thenReturn(List.of());

            invoiceMatchingService.recomputeForContract(CONTRACT_ID);

            verify(invoiceRepository).findByContractIdAndMatchStatusIn(
                    CONTRACT_ID,
                    List.of(InvoiceMatchStatus.UNMATCHED, InvoiceMatchStatus.SUGGESTED, InvoiceMatchStatus.COUNTERPARTY_MISMATCH));
        }

        @Test
        @Order(2)
        @DisplayName("recomputes each returned invoice and saves the batch")
        void recomputesAndSaves() {
            Contracts contract = contract(counterparty());
            FinancialValues candidate = financialValue(uid(100), contract, 1, 2026, 15000.0);
            ElectronicInvoice invoice = invoice(contract, "Vertice Legal S.r.l.", "IT12345678901",
                    new BigDecimal("15000.00"), LocalDate.of(2026, Month.JANUARY, 10));

            when(invoiceRepository.findByContractIdAndMatchStatusIn(any(UUID.class), any())).thenReturn(List.of(invoice));
            when(financialValuesRepository.findByContractId(CONTRACT_ID)).thenReturn(List.of(candidate));
            when(invoiceRepository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));

            List<ElectronicInvoice> result = invoiceMatchingService.recomputeForContract(CONTRACT_ID);

            assertEquals(1, result.size());
            assertEquals(InvoiceMatchStatus.SUGGESTED, result.get(0).getMatchStatus());
        }
    }
}
