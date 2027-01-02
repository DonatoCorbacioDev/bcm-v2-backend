package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Month;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.SepaPaymentBatchDTO;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.SepaPaymentBatch;
import com.donatodev.bcm_backend.exception.ContractNotFoundException;
import com.donatodev.bcm_backend.exception.IbanMismatchException;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.repository.OrganizationRepository;
import com.donatodev.bcm_backend.repository.SepaPaymentBatchRepository;
import com.donatodev.bcm_backend.security.SecurityEvents;

@ExtendWith(MockitoExtension.class)
class SepaPaymentServiceTest {


    @BeforeEach
    void setup() {
        TenantContext.set(ORG_ID);
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(new UsernamePasswordAuthenticationToken("admin", null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        SecurityContextHolder.setContext(ctx);
    }

    @AfterEach
    void leaveTenant() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private static final UUID CONTRACT_ID = uid(1);
    private static final UUID ORG_ID = uid(5);

    @Mock private ContractAccessGuard contractAccessGuard;
    @Mock private ElectronicInvoiceRepository invoiceRepository;
    @Mock private OrganizationRepository organizationRepository;
    @Mock private SepaPaymentBatchRepository batchRepository;
    @Mock private LocalStorageService localStorageService;
    @Mock private CounterpartiesRepository counterpartiesRepository;
    @Mock private AuditLogService auditLogService;
    @Mock private SecurityEvents securityEvents;
    @Mock private IbanCheck ibanCheck;

    @InjectMocks
    private SepaPaymentService sepaPaymentService;

    private Contracts fakeContract() {
        Contracts c = new Contracts();
        c.setId(CONTRACT_ID);
        return c;
    }

    private Organization fakeOrganization(String iban, String bic) {
        return Organization.builder().id(ORG_ID).name("Acme S.r.l.").iban(iban).bic(bic).build();
    }

    private ElectronicInvoice fakeInvoice(UUID id, String supplierIban, String currency, BigDecimal amount) {
        ElectronicInvoice invoice = new ElectronicInvoice();
        invoice.setId(id);
        invoice.setSupplierName("Fornitore " + id);
        invoice.setSupplierIban(supplierIban);
        invoice.setSupplierBic("COBADEFFXXX");
        invoice.setCurrency(currency);
        invoice.setTotalAmount(amount);
        invoice.setInvoiceNumber("INV-" + id);
        return invoice;
    }

    @Nested
    @DisplayName("fileNameFor")
    class FileNameFor {

        private final LocalDate date = LocalDate.of(2026, Month.DECEMBER, 6);

        private Contracts withNumber(String number) {
            Contracts c = fakeContract();
            c.setContractNumber(number);
            return c;
        }

        @Test
        @DisplayName("names the file after the contract number people know")
        void usesContractNumber() {
            assertEquals("sepa-NRT-119-2026-12-06.xml", SepaPaymentService.fileNameFor(withNumber("NRT-119"), date));
        }

        @Test
        @DisplayName("keeps only safe characters from a number typed by a user")
        void cleansTypedNumber() {
            assertEquals("sepa-2026-acquisti-n.4-2026-12-06.xml",
                    SepaPaymentService.fileNameFor(withNumber(" /2026 acquisti/n.4\\"), date));
        }

        @Test
        @DisplayName("cuts a very long number")
        void cutsLongNumber() {
            String name = SepaPaymentService.fileNameFor(withNumber("A".repeat(200)), date);
            assertEquals("sepa-" + "A".repeat(60) + "-2026-12-06.xml", name);
        }

        @Test
        @DisplayName("drops dots and dashes at the ends, keeps them inside")
        void trimsDotsAtTheEnds() {
            assertEquals("sepa-NRT.1-2-2026-12-06.xml", SepaPaymentService.fileNameFor(withNumber(".-NRT.1-2.-"), date));
        }

        @Test
        @DisplayName("leaves no dash at the cut")
        void noDashAtCut() {
            String name = SepaPaymentService.fileNameFor(withNumber("A".repeat(59) + "/B"), date);
            assertEquals("sepa-" + "A".repeat(59) + "-2026-12-06.xml", name);
        }

        @Test
        @DisplayName("falls back to the id when the number has nothing usable or is missing")
        void fallsBackToId() {
            assertEquals("sepa-" + CONTRACT_ID + "-2026-12-06.xml", SepaPaymentService.fileNameFor(withNumber("///"), date));
            assertEquals("sepa-" + CONTRACT_ID + "-2026-12-06.xml", SepaPaymentService.fileNameFor(withNumber(null), date));
        }
    }

    @Nested
    @DisplayName("createSepaPayment")
    class CreateSepaPayment {

        @Test
        @DisplayName("happy path: builds a valid pain.001 XML, persists batch, tags invoices")
        void shouldCreateSepaPayment() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice1 = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            ElectronicInvoice invoice2 = fakeInvoice(uid(11), "FR1420041010050500013M02606", "EUR", new BigDecimal("50.50"));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, List.of(uid(10), uid(11))))
                    .thenReturn(List.of(invoice1, invoice2));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any()))
                    .thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> {
                SepaPaymentBatch batch = inv.getArgument(0);
                batch.setId(uid(99));
                return batch;
            });

            LocalDate executionDate = LocalDate.now().plusDays(1);
            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, List.of(uid(10), uid(11)), executionDate);

            assertEquals("application/xml", result.contentType());
            assertEquals("sepa-" + CONTRACT_ID + "-" + executionDate + ".xml", result.fileName());

            Document doc = parse(result.bytes());
            assertEquals("2", textOf(doc, "NbOfTxs"));
            assertEquals(2, doc.getElementsByTagName("CdtTrfTxInf").getLength());
            assertEquals(0, new BigDecimal("150.50").compareTo(new BigDecimal(textOf(doc, "CtrlSum"))));
            assertTrue(xmlContains(doc, "IBAN", "DE89370400440532013000"));
            assertTrue(xmlContains(doc, "IBAN", "IT60X0542811101000000123456"));
            assertTrue(xmlContains(doc, "IBAN", "FR1420041010050500013M02606"));

            verify(invoiceRepository).saveAll(List.of(invoice1, invoice2));
            assertEquals(uid(99), invoice1.getSepaBatch().getId());
            assertEquals(uid(99), invoice2.getSepaBatch().getId());
        }

        @Test
        @DisplayName("throws when the organization has no IBAN configured")
        void shouldThrowWhenOrgHasNoIban() {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization(null, null);
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));

            List<UUID> invoiceIds = List.of(uid(10));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
            verify(batchRepository, never()).save(any());
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @MethodSource("invalidIbanScenarios")
        @DisplayName("throws when a required IBAN is missing or blank")
        void shouldThrowForInvalidIban(String description, String orgIban, String invoiceIban) {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization(orgIban, "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), invoiceIban, "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
        }

        static Stream<Arguments> invalidIbanScenarios() {
            return Stream.of(
                    Arguments.of("invoice supplier IBAN is null", "DE89370400440532013000", null),
                    Arguments.of("invoice supplier IBAN is blank", "DE89370400440532013000", "   "),
                    Arguments.of("organization IBAN is blank", "   ", "IT60X0542811101000000123456")
            );
        }

        @Test
        @DisplayName("throws when a selected invoice is already part of a SEPA batch")
        void shouldThrowWhenInvoiceAlreadyBatched() {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            invoice.setSepaBatch(SepaPaymentBatch.builder().id(uid(1)).build());

            List<UUID> invoiceIds = List.of(uid(10));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
            verify(securityEvents).recordEvent(eq(SecurityEvents.Type.DUPLICATE_PAYMENT_REFUSED),
                    eq("ElectronicInvoice"), eq(uid(10)), any());
        }

        @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
        @org.junit.jupiter.params.provider.ValueSource(strings = {"MP12", "MP19", "MP08"})
        @DisplayName("refuses an invoice not paid by bank transfer: RiBa and direct debits would be paid twice")
        void shouldRefuseInvoiceNotPaidByTransfer(String method) {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            invoice.setPaymentMethod(method);

            List<UUID> invoiceIds = List.of(uid(10));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
            assertTrue(e.getMessage().contains("non si paga con bonifico"));
        }

        @Test
        @DisplayName("pays what the invoice asks for, not its total: 1,020 of 1,220 with a withholding (review of 2 January 2027)")
        void shouldPayTheAmountToPay() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("1220.00"));
            invoice.setPaymentAmount(new BigDecimal("1020.00"));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, List.of(uid(10)))).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, List.of(uid(10)), LocalDate.now().plusDays(1));

            Document doc = parse(result.bytes());
            assertEquals("1020.00", textOf(doc, "InstdAmt"));
            assertEquals(0, new BigDecimal("1020.00").compareTo(new BigDecimal(textOf(doc, "CtrlSum"))));
        }

        @Test
        @DisplayName("refuses an invoice in instalments: one transfer of the total would pay them all on the first date")
        void shouldRefuseInvoiceInInstallments() {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("1220.00"));
            invoice.setPaymentInstallments(2);

            List<UUID> invoiceIds = List.of(uid(10));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
            assertTrue(e.getMessage().contains("è divisa in 2 rate"));
            verify(batchRepository, never()).save(any());
        }

        @Test
        @DisplayName("throws when some invoice IDs don't belong to the contract")
        void shouldThrowWhenInvoiceIdsNotFound() {
            Contracts contract = fakeContract();
            List<UUID> invoiceIds = List.of(uid(10), uid(11));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds))
                    .thenReturn(List.of(fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", BigDecimal.TEN)));

            assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
        }

        @Test
        @DisplayName("throws when selected invoices mix currencies")
        void shouldThrowWhenCurrenciesMixed() {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice1 = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", BigDecimal.TEN);
            ElectronicInvoice invoice2 = fakeInvoice(uid(11), "FR1420041010050500013M02606", "USD", BigDecimal.TEN);

            List<UUID> invoiceIds = List.of(uid(10), uid(11));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds))
                    .thenReturn(List.of(invoice1, invoice2));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
        }

        @Test
        @DisplayName("throws when the requested execution date is in the past")
        void shouldThrowWhenExecutionDateInPast() {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", BigDecimal.TEN);
            List<UUID> invoiceIds = List.of(uid(10));
            LocalDate pastDate = LocalDate.now().minusDays(1);

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, pastDate));
        }

        @Test
        @DisplayName("defaults the execution date to today when none is requested")
        void shouldDefaultExecutionDateToToday() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            Document doc = parse(result.bytes());
            assertEquals(LocalDate.now().toString(), textOf(doc, "ReqdExctnDt"));
        }

        @Test
        @DisplayName("refuses a payment when the request carries no organization")
        void shouldThrowWhenNoTenantContextAndContractHasNoOrganization() {
            TenantContext.clear();
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(fakeContract());
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, List.of(uid(10)))).thenReturn(List.of(invoice));
            LocalDate tomorrow = LocalDate.now().plusDays(1);
            List<UUID> invoiceIds = List.of(uid(10));

            assertThrows(com.donatodev.bcm_backend.exception.MissingTenantException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, tomorrow));
            verify(organizationRepository, never()).findById(any());
        }

        @Test
        @DisplayName("throws when the tenant's organization id doesn't resolve to an organization")
        void shouldThrowWhenTenantOrganizationNotFound() {
            Contracts contract = fakeContract();
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.empty());

            assertThrows(IllegalArgumentException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
        }

        @Test
        @DisplayName("defaults an invoice's currency to EUR when it isn't set")
        void shouldDefaultInvoiceCurrencyToEurWhenMissing() {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", null, new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            ArgumentCaptor<SepaPaymentBatch> captor = ArgumentCaptor.forClass(SepaPaymentBatch.class);
            when(batchRepository.save(captor.capture())).thenAnswer(inv -> inv.getArgument(0));

            sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            assertEquals("EUR", captor.getValue().getCurrency());
        }

        @Test
        @DisplayName("creates a zero-transaction batch when no invoice ids are given")
        void shouldCreateZeroInvoiceBatchWhenInvoiceIdsEmpty() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            List<UUID> invoiceIds = List.of();

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of());
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            ArgumentCaptor<SepaPaymentBatch> captor = ArgumentCaptor.forClass(SepaPaymentBatch.class);
            when(batchRepository.save(captor.capture())).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            assertEquals("EUR", captor.getValue().getCurrency());
            assertEquals("0", textOf(parse(result.bytes()), "NbOfTxs"));
        }

        @Test
        @DisplayName("falls back to NOTPROVIDED and a generic remittance when the invoice has no number")
        void shouldFallBackWhenInvoiceNumberMissing() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            invoice.setInvoiceNumber(null);
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            Document doc = parse(result.bytes());
            assertEquals("NOTPROVIDED", textOf(doc, "EndToEndId"));
            assertEquals("Pagamento fattura " + uid(10), textOf(doc, "Ustrd"));
        }

        @Test
        @DisplayName("uses NOTPROVIDED when the invoice number sanitizes to an empty string")
        void shouldUseNotProvidedWhenInvoiceNumberSanitizesToEmpty() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            invoice.setInvoiceNumber("###");
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            assertEquals("NOTPROVIDED", textOf(parse(result.bytes()), "EndToEndId"));
        }

        @Test
        @DisplayName("defaults a missing invoice amount to zero in the XML")
        void shouldDefaultInvoiceAmountToZeroWhenMissing() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", null);
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            assertEquals("0.00", textOf(parse(result.bytes()), "InstdAmt"));
        }

        @Test
        @DisplayName("uses NOTPROVIDED under DbtrAgt when the organization has no BIC")
        void shouldOmitOrganizationBicWhenMissing() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", null);
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            Document doc = parse(result.bytes());
            Element dbtrAgt = (Element) doc.getElementsByTagName("DbtrAgt").item(0);
            assertEquals(0, dbtrAgt.getElementsByTagName("BIC").getLength());
            assertEquals(1, dbtrAgt.getElementsByTagName("Othr").getLength());
        }

        @Test
        @DisplayName("uses NOTPROVIDED under CdtrAgt when the supplier has no BIC")
        void shouldOmitSupplierBicWhenMissing() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            invoice.setSupplierBic(null);
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            Document doc = parse(result.bytes());
            Element cdtrAgt = (Element) doc.getElementsByTagName("CdtrAgt").item(0);
            assertEquals(0, cdtrAgt.getElementsByTagName("BIC").getLength());
            assertEquals(1, cdtrAgt.getElementsByTagName("Othr").getLength());
        }

        @Test
        @DisplayName("uses NOTPROVIDED under DbtrAgt when the organization BIC is blank")
        void shouldOmitOrganizationBicWhenBlank() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "   ");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            Document doc = parse(result.bytes());
            Element dbtrAgt = (Element) doc.getElementsByTagName("DbtrAgt").item(0);
            assertEquals(0, dbtrAgt.getElementsByTagName("BIC").getLength());
            assertEquals(1, dbtrAgt.getElementsByTagName("Othr").getLength());
        }

        @Test
        @DisplayName("strips diacritics and truncates a debtor name longer than 70 characters")
        void shouldSanitizeAndTruncateLongOrganizationName() throws Exception {
            Contracts contract = fakeContract();
            String longName = "Società Élaboratà ".repeat(5); // > 70 chars, has diacritics
            Organization org = Organization.builder().id(ORG_ID).name(longName)
                    .iban("DE89370400440532013000").bic("COBADEFFXXX").build();
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            String nm = textOf(parse(result.bytes()), "Nm");
            assertTrue(nm.length() <= 70);
            assertTrue(nm.startsWith("Societa Elaborata"));
        }

        @Test
        @DisplayName("treats a missing organization name as an empty debtor name")
        void shouldUseEmptyNameWhenOrganizationNameIsNull() throws Exception {
            Contracts contract = fakeContract();
            Organization org = Organization.builder().id(ORG_ID).name(null)
                    .iban("DE89370400440532013000").bic("COBADEFFXXX").build();
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            FileDownload result = sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null);

            assertEquals("", textOf(parse(result.bytes()), "Nm"));
        }

        @Test
        @DisplayName("wraps a broken XML parser as an IllegalStateException")
        void shouldWrapParserConfigurationFailure() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            DocumentBuilderFactory brokenFactory = spy(DocumentBuilderFactory.newInstance());
            doThrow(new ParserConfigurationException("boom"))
                    .when(brokenFactory).newDocumentBuilder();

            try (MockedStatic<DocumentBuilderFactory> mocked = mockStatic(DocumentBuilderFactory.class)) {
                mocked.when(DocumentBuilderFactory::newInstance).thenReturn(brokenFactory);

                assertThrows(IllegalStateException.class,
                        () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
            }
        }

        @Test
        @DisplayName("wraps a broken XML transformer as an UncheckedIOException")
        void shouldWrapTransformerFailure() throws Exception {
            Contracts contract = fakeContract();
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));
            List<UUID> invoiceIds = List.of(uid(10));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            TransformerFactory brokenFactory = spy(TransformerFactory.newInstance());
            doThrow(new TransformerConfigurationException("boom"))
                    .when(brokenFactory).newTransformer();

            try (MockedStatic<TransformerFactory> mocked = mockStatic(TransformerFactory.class)) {
                mocked.when(TransformerFactory::newInstance).thenReturn(brokenFactory);

                assertThrows(java.io.UncheckedIOException.class,
                        () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));
            }
        }
    }

    @Nested
    @DisplayName("createSepaPayment: verified IBAN guard")
    class VerifiedIbanGuard {

        private Contracts fakeContractWithCounterparty(Counterparty counterparty) {
            Contracts c = fakeContract();
            c.setCounterparty(counterparty);
            return c;
        }

        @Test
        @DisplayName("learns the IBAN on the first payment for a counterparty and logs it")
        void shouldLearnIbanOnFirstPayment() {
            Counterparty counterparty = Counterparty.builder().id(uid(7)).name("Fornitore Srl").type(CounterpartyType.SUPPLIER).build();
            Contracts contract = fakeContractWithCounterparty(counterparty);
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, List.of(uid(10)))).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(counterpartiesRepository.save(any(Counterparty.class))).thenAnswer(inv -> inv.getArgument(0));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            sepaPaymentService.createSepaPayment(CONTRACT_ID, List.of(uid(10)), null);

            assertEquals("IT60X0542811101000000123456", counterparty.getVerifiedIban());
            verify(counterpartiesRepository).save(counterparty);
            verify(auditLogService).save(eq("VERIFIED_IBAN_LEARNED"), eq("Counterparty"), eq(uid(7)), eq("admin"), any(), any());
        }

        @Test
        @DisplayName("does not learn an IBAN while the supplier's invoices ask for different ones: one may be a fraudster's")
        void shouldRefuseFirstPaymentWhileIbansDisagree() {
            Counterparty counterparty = Counterparty.builder().id(uid(7)).name("Fornitore Srl").type(CounterpartyType.SUPPLIER).build();
            Contracts contract = fakeContractWithCounterparty(counterparty);
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT90X0306909606100000063524", "EUR", new BigDecimal("100.00"));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, List.of(uid(10)))).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(ibanCheck.hasDifferentIbans(counterparty)).thenReturn(true);

            List<UUID> ids = List.of(uid(10));
            IbanMismatchException ex = assertThrows(IbanMismatchException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, ids, null));

            assertTrue(ex.getMessage().contains("IBAN diversi"));
            assertNull(counterparty.getVerifiedIban());
            verify(counterpartiesRepository, never()).save(any());
            verify(batchRepository, never()).save(any());
            verify(auditLogService).save(eq("SEPA_IBAN_CONFLICT_BLOCKED"), eq("Counterparty"), eq(uid(7)), eq("admin"), any(), any());
        }

        @Test
        @DisplayName("refuses a manager's first payment to a counterparty with no verified IBAN, and records it")
        void shouldRefuseManagerSettingFirstVerifiedIban() {
            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(new UsernamePasswordAuthenticationToken("manager", null,
                    List.of(new SimpleGrantedAuthority("ROLE_MANAGER"))));
            SecurityContextHolder.setContext(ctx);
            Counterparty counterparty = Counterparty.builder().id(uid(7)).name("Fornitore Srl").type(CounterpartyType.SUPPLIER).build();
            Contracts contract = fakeContractWithCounterparty(counterparty);
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));

            List<UUID> invoiceIds = List.of(uid(10));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            IbanMismatchException ex = assertThrows(IbanMismatchException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));

            assertTrue(ex.getMessage().contains("non è ancora verificato"));
            assertEquals(null, counterparty.getVerifiedIban());
            verify(counterpartiesRepository, never()).save(any());
            verify(batchRepository, never()).save(any());
            verify(securityEvents).recordEvent(eq(SecurityEvents.Type.SEPA_UNVERIFIED_IBAN_REFUSED), eq("Counterparty"),
                    eq(uid(7)), contains("only an administrator may set"));
        }

        @Test
        @DisplayName("lets a manager pay once the counterparty's IBAN is verified and matches")
        void shouldAllowManagerWhenIbanVerified() {
            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(new UsernamePasswordAuthenticationToken("manager", null,
                    List.of(new SimpleGrantedAuthority("ROLE_MANAGER"))));
            SecurityContextHolder.setContext(ctx);
            Counterparty counterparty = Counterparty.builder().id(uid(7)).name("Fornitore Srl").type(CounterpartyType.SUPPLIER)
                    .verifiedIban("IT60X0542811101000000123456").build();
            Contracts contract = fakeContractWithCounterparty(counterparty);
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, List.of(uid(10)))).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            sepaPaymentService.createSepaPayment(CONTRACT_ID, List.of(uid(10)), null);

            verify(batchRepository).save(any(SepaPaymentBatch.class));
            verify(counterpartiesRepository, never()).save(any());
        }

        @Test
        @DisplayName("allows the payment when the invoice IBAN matches the verified one")
        void shouldAllowPaymentWhenIbanMatches() {
            Counterparty counterparty = Counterparty.builder().id(uid(7)).name("Fornitore Srl").type(CounterpartyType.SUPPLIER)
                    .verifiedIban("IT60X0542811101000000123456").build();
            Contracts contract = fakeContractWithCounterparty(counterparty);
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, List.of(uid(10)))).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));
            when(localStorageService.storeSepaPayment(eq(ORG_ID), eq(CONTRACT_ID), any())).thenReturn("sepa/5/1/uuid.xml");
            when(batchRepository.save(any(SepaPaymentBatch.class))).thenAnswer(inv -> inv.getArgument(0));

            sepaPaymentService.createSepaPayment(CONTRACT_ID, List.of(uid(10)), null);

            verify(counterpartiesRepository, never()).save(any());
            verify(auditLogService, never()).save(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("blocks the payment and logs it when the invoice IBAN differs from the verified one")
        void shouldBlockPaymentOnIbanMismatch() {
            Counterparty counterparty = Counterparty.builder().id(uid(7)).name("Fornitore Srl").type(CounterpartyType.SUPPLIER)
                    .verifiedIban("DE89370400440532013000").build();
            Contracts contract = fakeContractWithCounterparty(counterparty);
            Organization org = fakeOrganization("DE89370400440532013000", "COBADEFFXXX");
            ElectronicInvoice invoice = fakeInvoice(uid(10), "IT60X0542811101000000123456", "EUR", new BigDecimal("100.00"));

            List<UUID> invoiceIds = List.of(uid(10));
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(invoiceRepository.findByContractIdAndIdIn(CONTRACT_ID, invoiceIds)).thenReturn(List.of(invoice));
            when(organizationRepository.findById(ORG_ID)).thenReturn(Optional.of(org));

            assertThrows(IbanMismatchException.class,
                    () -> sepaPaymentService.createSepaPayment(CONTRACT_ID, invoiceIds, null));

            verify(batchRepository, never()).save(any());
            verify(counterpartiesRepository, never()).save(any());
            // Through SecurityEvents, whose own transaction outlives the rollback that follows.
            verify(securityEvents).recordEvent(eq(SecurityEvents.Type.SEPA_IBAN_MISMATCH_BLOCKED), eq("Counterparty"),
                    eq(uid(7)), contains("does not match verified IBAN"));
            verify(auditLogService, never()).save(any(), any(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("getPayments / downloadPayment")
    class GetAndDownload {

        @Test
        @DisplayName("getPayments: maps batches to DTOs")
        void shouldListPayments() {
            Contracts contract = fakeContract();
            SepaPaymentBatch batch = SepaPaymentBatch.builder()
                    .id(uid(1)).contract(contract).executionDate(LocalDate.now())
                    .totalAmount(new BigDecimal("10.00")).currency("EUR")
                    .numberOfTransactions(1).fileName("sepa-1.xml").build();

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(batchRepository.findByContractIdOrderByCreatedAtDesc(CONTRACT_ID)).thenReturn(List.of(batch));

            List<SepaPaymentBatchDTO> result = sepaPaymentService.getPayments(CONTRACT_ID);

            assertEquals(1, result.size());
            assertEquals("sepa-1.xml", result.get(0).fileName());
        }

        @Test
        @DisplayName("downloadPayment: returns stored bytes")
        void shouldDownloadPayment() {
            Contracts contract = fakeContract();
            SepaPaymentBatch batch = SepaPaymentBatch.builder()
                    .id(uid(1)).contract(contract).storagePath("sepa/5/1/uuid.xml").fileName("sepa-1.xml").build();

            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(batchRepository.findByIdAndContractId(uid(1), CONTRACT_ID)).thenReturn(Optional.of(batch));
            when(localStorageService.readDocument("sepa/5/1/uuid.xml")).thenReturn("<xml/>".getBytes());

            FileDownload result = sepaPaymentService.downloadPayment(CONTRACT_ID, uid(1));

            assertEquals("sepa-1.xml", result.fileName());
        }

        @Test
        @DisplayName("downloadPayment: throws when batch not found for contract")
        void shouldThrowWhenBatchNotFound() {
            Contracts contract = fakeContract();
            when(contractAccessGuard.getContractInScope(CONTRACT_ID)).thenReturn(contract);
            when(batchRepository.findByIdAndContractId(uid(1), CONTRACT_ID)).thenReturn(Optional.empty());

            UUID id1 = uid(1);
            assertThrows(ContractNotFoundException.class,
                    () -> sepaPaymentService.downloadPayment(CONTRACT_ID, id1));
        }
    }

    private Document parse(byte[] xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    private String textOf(Document doc, String tagName) {
        NodeList nodes = doc.getElementsByTagName(tagName);
        return nodes.item(0).getTextContent();
    }

    private boolean xmlContains(Document doc, String tagName, String value) {
        NodeList nodes = doc.getElementsByTagName(tagName);
        for (int i = 0; i < nodes.getLength(); i++) {
            if (value.equals(nodes.item(i).getTextContent())) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("without a signed-in user nobody is an administrator")
    void noSessionIsNotAdmin() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        org.assertj.core.api.Assertions.assertThat(SepaPaymentService.callerIsAdmin()).isFalse();
    }
}
