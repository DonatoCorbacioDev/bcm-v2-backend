package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.HomeAttentionDTO;
import com.donatodev.bcm_backend.dto.HomeAttentionDTO.Type;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.ElectronicInvoice;
import com.donatodev.bcm_backend.entity.InvoiceMatchStatus;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.SepaPaymentBatch;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;

@ExtendWith(MockitoExtension.class)
@DisplayName("Home: what needs attention")
class HomeAttentionServiceTest {


    @BeforeEach
    void enterTenant() {
        TenantContext.set(ORG);
    }

    @AfterEach
    void leaveTenant() {
        TenantContext.clear();
    }

    private static final UUID ORG = uid(3);
    private static final String VERIFIED_IBAN = "IT17M0503411701000062194812";

    @Mock private ContractsRepository contractsRepository;
    @Mock private ElectronicInvoiceRepository invoiceRepository;
    @Mock private CurrentUserResolver currentUserResolver;
    @Mock private IbanCheck ibanCheck;
    @InjectMocks private HomeAttentionService service;

    private final LocalDate today = LocalDate.now(ZoneId.systemDefault());
    private final Organization org = Organization.builder().id(ORG).name("Nortiva").build();
    private final Managers marco = manager(uid(4), "Marco", "Bellini");
    private final Managers anna = manager(uid(5), "Anna", "Verdi");

    private static Managers manager(UUID id, String first, String last) {
        Managers m = new Managers();
        m.setId(id);
        m.setFirstName(first);
        m.setLastName(last);
        return m;
    }

    private void loggedInAs(String role, Managers manager) {
        when(currentUserResolver.resolve()).thenReturn(Users.builder().id(uid(1)).username("u")
                .role(Roles.builder().role(role).build()).manager(manager).organization(org).build());
    }

    private Contracts contract(String number, LocalDate endDate, Managers manager) {
        return Contracts.builder().id(uid(number.hashCode())).contractNumber(number)
                .counterparty(Counterparty.builder().name("Fornitore " + number).type(CounterpartyType.SUPPLIER)
                        .verifiedIban(VERIFIED_IBAN).build())
                .status(ContractStatus.ACTIVE).startDate(endDate.minusYears(1)).endDate(endDate)
                .manager(manager).organization(org).build();
    }

    private ElectronicInvoice invoice(Contracts contract, InvoiceMatchStatus status, String iban) {
        ElectronicInvoice i = new ElectronicInvoice();
        i.setId(uid(77));
        i.setContract(contract);
        i.setInvoiceNumber("2026/118");
        i.setInvoiceDate(today.minusDays(3));
        i.setTotalAmount(new BigDecimal("4800.00"));
        i.setSupplierIban(iban);
        i.setMatchStatus(status);
        i.setOrgId(ORG);
        return i;
    }

    @Test
    @DisplayName("Lists the notice deadline of a tacit renewal, not its far end date")
    void noticeDeadline() {
        loggedInAs("ADMIN", null);
        Contracts maintenance = contract("MAN-1", today.plusDays(110), marco);
        maintenance.setAutoRenew(true);
        maintenance.setNoticeDays(90);
        maintenance.setRenewalMonths(12);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(maintenance));

        HomeAttentionDTO home = service.getAttention();

        HomeAttentionDTO.Item item = home.items().get(0);
        assertEquals(Type.NOTICE_DEADLINE, item.type());
        assertEquals(today.plusDays(20), item.dueDate());
        assertEquals(20, item.daysLeft());
        assertEquals(12, item.renewalMonths());
        assertEquals("Marco Bellini", item.managerName());
        assertEquals(1, home.dueSoonCount());
    }

    @Test
    @DisplayName("Drops a tacit renewal whose deadline has passed: it renews, there is nothing left to do")
    void passedDeadline() {
        loggedInAs("ADMIN", null);
        Contracts c = contract("MAN-2", today.plusDays(10), marco);
        c.setAutoRenew(true);
        c.setNoticeDays(90);
        c.setRenewalMonths(12);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(c));

        assertEquals(List.of(), service.getAttention().items());
    }

    @Test
    @DisplayName("Asks to check a tacit renewal whose terms aren't complete when its end date is near")
    void renewalToCheck() {
        loggedInAs("ADMIN", null);
        Contracts c = contract("MAN-3", today.plusDays(5), marco);
        c.setAutoRenew(true);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(c));

        assertEquals(Type.RENEWAL_TO_CHECK, service.getAttention().items().get(0).type());
    }

    @Test
    @DisplayName("Lists ordinary contracts ending within 30 days, and only those")
    void expiries() {
        loggedInAs("ADMIN", null);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(
                contract("FAR", today.plusDays(31), marco),
                contract("SOON", today.plusDays(25), marco),
                contract("SOONER", today.plusDays(12), marco),
                contract("PAST", today.minusDays(1), marco)));

        HomeAttentionDTO home = service.getAttention();

        assertEquals(List.of("SOONER", "SOON"), home.items().stream().map(HomeAttentionDTO.Item::contractNumber).toList());
        assertTrue(home.items().stream().allMatch(i -> i.type() == Type.EXPIRY));
        assertEquals(2, home.dueSoonCount());
    }

    @Test
    @DisplayName("Puts a changed IBAN first, contract dates next, invoices to match last; counters match the list")
    void orderAndCounters() {
        loggedInAs("ADMIN", null);
        Contracts advisory = contract("FER-1", today.plusDays(400), marco);
        Contracts cloud = contract("NUV-1", today.plusDays(12), marco);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(cloud, advisory));
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of(
                invoice(cloud, InvoiceMatchStatus.SUGGESTED, VERIFIED_IBAN),
                invoice(advisory, InvoiceMatchStatus.CONFIRMED, "IT60X0542811101000000123456")));

        HomeAttentionDTO home = service.getAttention();

        assertEquals(List.of(Type.IBAN_CHANGED, Type.EXPIRY, Type.INVOICE_TO_MATCH),
                home.items().stream().map(HomeAttentionDTO.Item::type).toList());
        assertEquals(1, home.dueSoonCount());
        assertEquals(1, home.invoicesToMatchCount());
        assertEquals(1, home.ibanAlertsCount());
        assertEquals(30, home.windowDays());
    }

    @Test
    @DisplayName("Compares IBANs like the SEPA check: spaces and case don't count as a change")
    void ibanComparison() {
        Counterparty supplier = Counterparty.builder().verifiedIban(VERIFIED_IBAN).build();
        ElectronicInvoice same = invoice(null, InvoiceMatchStatus.CONFIRMED, "it17 m050 3411 7010 0006 2194 812");
        ElectronicInvoice none = invoice(null, InvoiceMatchStatus.CONFIRMED, null);

        assertEquals(false, IbanCheck.needsCheck(same, supplier, false));
        assertEquals(false, IbanCheck.needsCheck(none, supplier, false));
        assertEquals(false, IbanCheck.needsCheck(same, Counterparty.builder().build(), false));
        // Normalized on both sides, so a verified IBAN stored with spaces or lowercase still matches.
        Counterparty storedLoosely = Counterparty.builder().verifiedIban("it17 m050 3411 7010 0006 2194 812").build();
        assertEquals(false, IbanCheck.needsCheck(
                invoice(null, InvoiceMatchStatus.CONFIRMED, VERIFIED_IBAN), storedLoosely, false));
        assertEquals(true, IbanCheck.needsCheck(
                invoice(null, InvoiceMatchStatus.CONFIRMED, "IT60X0542811101000000123456"), supplier, false));
        // With no verified IBAN: checked only when the supplier's invoices disagree.
        assertEquals(true, IbanCheck.needsCheck(same, Counterparty.builder().build(), true));
        assertEquals(false, IbanCheck.needsCheck(same, null, true));
        // RiBa: the supplier collects, no money goes to that IBAN, so no alert.
        ElectronicInvoice riba = invoice(null, InvoiceMatchStatus.CONFIRMED, "IT60X0542811101000000123456");
        riba.setPaymentMethod("MP12");
        assertEquals(false, IbanCheck.needsCheck(riba, supplier, false));
    }

    @Test
    @DisplayName("With no verified IBAN, flags the invoices of a supplier whose invoices ask for different IBANs")
    void differentIbansWithoutAVerifiedOne() {
        loggedInAs("ADMIN", null);
        Contracts unverified = contract("NEW-1", today.plusDays(400), marco);
        unverified.getCounterparty().setVerifiedIban(null);
        unverified.getCounterparty().setId(uid(501));
        Contracts calm = contract("CALM-1", today.plusDays(400), marco);
        calm.getCounterparty().setVerifiedIban(null);
        calm.getCounterparty().setId(uid(502));
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(unverified, calm));
        when(ibanCheck.suppliersWithDifferentIbans(ORG)).thenReturn(java.util.Set.of(uid(501)));
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of(
                invoice(unverified, InvoiceMatchStatus.CONFIRMED, "IT60X0542811101000000123456"),
                invoice(calm, InvoiceMatchStatus.CONFIRMED, "IT60X0542811101000000123456")));

        HomeAttentionDTO home = service.getAttention();

        assertEquals(List.of(Type.IBAN_CONFLICT), home.items().stream().map(HomeAttentionDTO.Item::type).toList());
        assertEquals("NEW-1", home.items().get(0).contractNumber());
        assertEquals(1, home.ibanAlertsCount());
    }

    @Test
    @DisplayName("Shows a MANAGER only their own contracts and invoices")
    void managerScope() {
        loggedInAs("MANAGER", marco);
        Contracts mine = contract("MINE", today.plusDays(10), marco);
        Contracts colleague = contract("THEIRS", today.plusDays(10), anna);
        when(contractsRepository.findByManagerIdAndStatus(uid(4), ContractStatus.ACTIVE)).thenReturn(List.of(mine));
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of(
                invoice(colleague, InvoiceMatchStatus.UNMATCHED, "IT60X0542811101000000123456")));

        HomeAttentionDTO home = service.getAttention();

        assertEquals(List.of("MINE"), home.items().stream().map(HomeAttentionDTO.Item::contractNumber).toList());
        assertEquals(0, home.invoicesToMatchCount());
        assertEquals(0, home.ibanAlertsCount());
        verify(contractsRepository, never()).findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG);
    }

    @Test
    @DisplayName("Skips invoices already paid: they are not returned by the query")
    void paidInvoicesAreExcludedByTheQuery() {
        loggedInAs("ADMIN", null);
        ElectronicInvoice paid = invoice(contract("NUV-2", today.plusDays(300), marco), InvoiceMatchStatus.CONFIRMED,
                "IT60X0542811101000000123456");
        paid.setSepaBatch(new SepaPaymentBatch());
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of());

        assertEquals(0, service.getAttention().ibanAlertsCount());
    }

    @Test
    @DisplayName("Refuses, without querying, a request that carries no organization")
    void failsClosedWithoutTenant() {
        TenantContext.clear();

        assertThrows(com.donatodev.bcm_backend.exception.MissingTenantException.class, () -> service.getAttention());
        verifyNoInteractions(contractsRepository, invoiceRepository, currentUserResolver);
    }

    @Test
    @DisplayName("Returns nothing for a MANAGER user not linked to a manager")
    void managerWithoutManagerRecord() {
        loggedInAs("MANAGER", null);

        assertEquals(List.of(), service.getAttention().items());
        verifyNoInteractions(contractsRepository, invoiceRepository);
    }

    @Test
    @DisplayName("Skips contracts without an end date and tacit renewals whose end date is still far")
    void skipsWhatHasNoDateToAct() {
        loggedInAs("ADMIN", null);
        Contracts open = contract("OPEN-1", today.plusDays(5), marco);
        open.setEndDate(null);
        Contracts farRenewal = contract("FAR-1", today.plusDays(200), marco);
        farRenewal.setAutoRenew(true);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG))
                .thenReturn(List.of(open, farRenewal));
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of());

        assertEquals(List.of(), service.getAttention().items());
    }

    @Test
    @DisplayName("A notice deadline without the renewal length is a renewal to check, not a deadline")
    void deadlineWithoutRenewalLength() {
        loggedInAs("ADMIN", null);
        Contracts c = contract("MAN-9", today.plusDays(20), marco);
        c.setAutoRenew(true);
        c.setNoticeDays(10);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(c));
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of());

        assertEquals(Type.RENEWAL_TO_CHECK, service.getAttention().items().get(0).type());
    }

    @Test
    @DisplayName("Leaves out a notice deadline further than the window")
    void deadlineBeyondWindow() {
        loggedInAs("ADMIN", null);
        Contracts c = contract("MAN-10", today.plusDays(200), marco);
        c.setAutoRenew(true);
        c.setNoticeDays(30);
        c.setRenewalMonths(12);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of(c));
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of());

        assertEquals(List.of(), service.getAttention().items());
    }

    @Test
    @DisplayName("A manager sees only contracts of this organization, and invoices of contracts they follow")
    void managerScopeEdges() {
        loggedInAs("MANAGER", marco);
        Contracts mine = contract("MINE-1", today.plusDays(5), marco);
        Contracts otherOrg = contract("OTHER-1", today.plusDays(5), marco);
        otherOrg.setOrganization(Organization.builder().id(uid(99)).build());
        Contracts noOrg = contract("NOORG-1", today.plusDays(5), marco);
        noOrg.setOrganization(null);
        Contracts annas = contract("ANNA-1", today.plusDays(5), anna);
        Contracts unassigned = contract("NOBODY-1", today.plusDays(5), null);
        when(contractsRepository.findByManagerIdAndStatus(uid(4), ContractStatus.ACTIVE))
                .thenReturn(List.of(mine, otherOrg, noOrg));
        ElectronicInvoice orphan = invoice(mine, InvoiceMatchStatus.SUGGESTED, null);
        orphan.setContract(null);
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of(
                orphan,
                invoice(annas, InvoiceMatchStatus.SUGGESTED, null),
                invoice(unassigned, InvoiceMatchStatus.SUGGESTED, null),
                invoice(mine, InvoiceMatchStatus.SUGGESTED, null)));

        HomeAttentionDTO home = service.getAttention();

        // Their contract's deadline, then the one invoice of a contract they follow.
        assertEquals(List.of("MINE-1", "MINE-1"), home.items().stream().map(HomeAttentionDTO.Item::contractNumber).toList());
        assertEquals(1, home.invoicesToMatchCount());
    }

    @Test
    @DisplayName("Names an invoice by its contract's counterparty when the XML has no supplier name, and copes with no date")
    void invoiceFallbacks() {
        loggedInAs("ADMIN", null);
        when(contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, ORG)).thenReturn(List.of());
        Contracts c = contract("INV-1", today.plusDays(300), null);
        ElectronicInvoice named = invoice(c, InvoiceMatchStatus.SUGGESTED, null);
        named.setSupplierName("Nuvola Cloud Services S.r.l.");
        ElectronicInvoice unnamed = invoice(c, InvoiceMatchStatus.SUGGESTED, null);
        unnamed.setInvoiceDate(null);
        Contracts noCounterparty = contract("INV-2", today.plusDays(300), null);
        noCounterparty.setCounterparty(null);
        ElectronicInvoice orphan = invoice(c, InvoiceMatchStatus.SUGGESTED, null);
        orphan.setContract(null);
        when(invoiceRepository.findByOrgIdAndSepaBatchIsNull(ORG)).thenReturn(List.of(
                named, unnamed, invoice(noCounterparty, InvoiceMatchStatus.SUGGESTED, null), orphan));

        List<HomeAttentionDTO.Item> items = service.getAttention().items();

        assertEquals("Nuvola Cloud Services S.r.l.", items.get(0).counterpartyName());
        assertEquals("Fornitore INV-1", items.get(2).counterpartyName());
        assertEquals(null, items.get(2).daysLeft());
        assertEquals(null, items.get(1).counterpartyName());
    }
}
