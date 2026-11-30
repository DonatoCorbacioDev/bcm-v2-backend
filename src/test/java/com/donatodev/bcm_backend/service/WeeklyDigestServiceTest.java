package com.donatodev.bcm_backend.service;

import static org.mockito.ArgumentMatchers.any;
import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.OrganizationRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

@ExtendWith(MockitoExtension.class)
class WeeklyDigestServiceTest {

    @Mock OrganizationRepository organizationRepository;
    @Mock ContractsRepository contractsRepository;
    @Mock UsersRepository usersRepository;
    @Mock IEmailService emailService;

    @InjectMocks WeeklyDigestService weeklyDigestService;

    private Organization org(UUID id) {
        Organization o = new Organization();
        o.setId(id);
        o.setName("Acme S.r.l.");
        return o;
    }

    private Users admin(String email) {
        Managers m = new Managers();
        m.setEmail(email);
        Users u = new Users();
        u.setManager(m);
        return u;
    }

    private Users adminNoManager() {
        return new Users();
    }

    private Contracts contract(String number, String customer, LocalDate endDate) {
        Contracts c = new Contracts();
        c.setContractNumber(number);
        // Counterparty itself is always non-null (matches the real NOT NULL FK);
        // only its name can be null, to exercise the escapeHtml(null) -> "-"
        // dash-placeholder path the same way a null customerName used to.
        c.setCounterparty(Counterparty.builder().name(customer).type(CounterpartyType.CUSTOMER).build());
        c.setProjectName("Progetto Test");
        c.setEndDate(endDate);
        c.setStatus(ContractStatus.ACTIVE);
        return c;
    }

    @Nested
    @DisplayName("sendDigestForOrg()")
    class SendDigestForOrg {

        @Test
        @DisplayName("Sends one email per admin when expiring contracts exist")
        void sendsEmailPerAdmin() {
            Organization o = org(uid(1));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(1)))
                    .thenReturn(List.of(contract("C-001", "Rossi S.r.l.", today.plusDays(5))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(1), "ADMIN"))
                    .thenReturn(List.of(admin("admin1@example.com"), admin("admin2@example.com")));

            int sent = weeklyDigestService.sendDigestForOrg(o);

            assertThat(sent).isEqualTo(2);
            verify(emailService, times(2)).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("Sends no emails when there are no admin users")
        void sendsNothingWhenNoAdmins() {
            Organization o = org(uid(2));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(2)))
                    .thenReturn(List.of(contract("C-002", "Rossi S.r.l.", today.plusDays(5))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(2), "ADMIN"))
                    .thenReturn(List.of());

            int sent = weeklyDigestService.sendDigestForOrg(o);

            assertThat(sent).isZero();
            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("Skips admin users with no linked manager")
        void skipsUserWithNoManager() {
            Organization o = org(uid(3));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(3)))
                    .thenReturn(List.of(contract("C-003", "Rossi S.r.l.", today.plusDays(5))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(3), "ADMIN"))
                    .thenReturn(List.of(adminNoManager()));

            int sent = weeklyDigestService.sendDigestForOrg(o);

            assertThat(sent).isZero();
        }

        @Test
        @DisplayName("Skips admin whose manager has a null email")
        void skipsAdminWithNullManagerEmail() {
            Organization o = org(uid(6));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(6)))
                    .thenReturn(List.of(contract("C-006", "Rossi S.r.l.", today.plusDays(5))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(6), "ADMIN"))
                    .thenReturn(List.of(admin(null)));

            int sent = weeklyDigestService.sendDigestForOrg(o);

            assertThat(sent).isZero();
            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("Skips admin whose manager has a blank email")
        void skipsAdminWithBlankManagerEmail() {
            Organization o = org(uid(7));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(7)))
                    .thenReturn(List.of(contract("C-007", "Rossi S.r.l.", today.plusDays(5))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(7), "ADMIN"))
                    .thenReturn(List.of(admin("   ")));

            int sent = weeklyDigestService.sendDigestForOrg(o);

            assertThat(sent).isZero();
            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("Subject mentions expiring count")
        void subjectMentionsCount() {
            Organization o = org(uid(4));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(4)))
                    .thenReturn(List.of(
                            contract("C-001", "ClienteA", today.plusDays(3)),
                            contract("C-002", "ClienteB", today.plusDays(10))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(4), "ADMIN"))
                    .thenReturn(List.of(admin("admin@test.com")));

            weeklyDigestService.sendDigestForOrg(o);

            verify(emailService).sendEmail(
                    eq("admin@test.com"),
                    contains("2 contratti in scadenza"),
                    anyString());
        }

        @Test
        @DisplayName("Sends nothing when there are no expiring contracts, even with admins present")
        void sendsNothingWhenNoExpiring() {
            Organization o = org(uid(5));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(5)))
                    .thenReturn(List.of());

            int sent = weeklyDigestService.sendDigestForOrg(o);

            assertThat(sent).isZero();
            verify(usersRepository, never()).findByOrganizationIdAndRoleRole(any(UUID.class), anyString());
            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }
    }

    @Nested
    @DisplayName("buildHtmlBody()")
    class BuildHtmlBody {

        @Test
        @DisplayName("Contains org name in header")
        void containsOrgName() {
            String html = weeklyDigestService.buildHtmlBody(
                    "Acme S.r.l.", LocalDate.now(), List.of());
            assertThat(html).contains("Acme S.r.l.");
        }

        @Test
        @DisplayName("Contains empty state message when no expiring contracts")
        void emptyStateWhenNoExpiring() {
            String html = weeklyDigestService.buildHtmlBody(
                    "Acme", LocalDate.now(), List.of());
            assertThat(html).contains("Nessun contratto in scadenza");
        }

        @Test
        @DisplayName("Shows contract rows when expiring contracts exist")
        void showsContractRows() {
            LocalDate today = LocalDate.now();
            List<Contracts> expiring = List.of(
                    contract("C-001", "Rossi S.r.l.", today.plusDays(5)));
            String html = weeklyDigestService.buildHtmlBody("Acme", today, expiring);
            assertThat(html).contains("C-001").contains("Rossi S.r.l.");
        }

        @Test
        @DisplayName("Shows critical section for contracts <= 7 days")
        void showsCriticalSection() {
            LocalDate today = LocalDate.now();
            List<Contracts> expiring = List.of(
                    contract("C-CRIT", "Urgente S.r.l.", today.plusDays(3)));
            String html = weeklyDigestService.buildHtmlBody("Acme", today, expiring);
            assertThat(html).contains("critici").contains("C-CRIT");
        }

        @Test
        @DisplayName("Escapes HTML special characters in customer name")
        void escapesHtml() {
            LocalDate today = LocalDate.now();
            List<Contracts> expiring = List.of(
                    contract("C-XSS", "<script>alert('xss')</script>", today.plusDays(10)));
            String html = weeklyDigestService.buildHtmlBody("Acme", today, expiring);
            assertThat(html)
                    .doesNotContain("<script>")
                    .contains("&lt;script&gt;");
        }

        @Test
        @DisplayName("Shows overflow message when more than 5 contracts")
        void showsOverflowMessage() {
            LocalDate today = LocalDate.now();
            List<Contracts> expiring = List.of(
                    contract("C-1", "A", today.plusDays(20)),
                    contract("C-2", "B", today.plusDays(21)),
                    contract("C-3", "C", today.plusDays(22)),
                    contract("C-4", "D", today.plusDays(23)),
                    contract("C-5", "E", today.plusDays(24)),
                    contract("C-6", "F", today.plusDays(25)));
            String html = weeklyDigestService.buildHtmlBody("Acme", today, expiring);
            assertThat(html).contains("+ 1 altri contratti");
        }

        @Test
        @DisplayName("Critical section skips a contract with a null end date beyond the row limit")
        void criticalSectionSkipsNullEndDateBeyondRowLimit() {
            LocalDate today = LocalDate.now();
            Contracts nullEndDate = contract("C-NULL", "NoEndDate S.r.l.", today.plusDays(1));
            nullEndDate.setEndDate(null);
            List<Contracts> expiring = List.of(
                    contract("C-1", "A", today.plusDays(20)),
                    contract("C-2", "B", today.plusDays(21)),
                    contract("C-3", "C", today.plusDays(22)),
                    contract("C-4", "D", today.plusDays(23)),
                    contract("C-5", "E", today.plusDays(24)),
                    nullEndDate);

            String html = weeklyDigestService.buildHtmlBody("Acme", today, expiring);

            assertThat(html).doesNotContain("C-NULL");
        }

        @Test
        @DisplayName("Critical section shows a dash placeholder when projectName is null")
        void criticalSectionShowsDashForNullProjectName() {
            LocalDate today = LocalDate.now();
            Contracts noProject = contract("C-NOPROJ", "NoProject S.r.l.", today.plusDays(2));
            noProject.setProjectName(null);

            String html = weeklyDigestService.buildHtmlBody("Acme", today, List.of(noProject));

            assertThat(html).contains("C-NOPROJ").contains("—");
        }

        @Test
        @DisplayName("Shows a dash placeholder when customerName is null")
        void showsDashForNullCustomerName() {
            LocalDate today = LocalDate.now();
            Contracts noCustomer = contract("C-NOCUST", null, today.plusDays(20));

            String html = weeklyDigestService.buildHtmlBody("Acme", today, List.of(noCustomer));

            assertThat(html).contains("C-NOCUST").contains("—");
        }
    }

    @Nested
    @DisplayName("sendWeeklyDigests()")
    class SendWeeklyDigests {

        @Test
        @DisplayName("Processes all organizations and continues on failure")
        void processesAllOrgsAndContinuesOnFailure() {
            Organization o1 = org(uid(1));
            Organization o2 = org(uid(2));
            when(organizationRepository.findAll()).thenReturn(List.of(o1, o2));

            LocalDate today = LocalDate.now();

            // org 1: throws
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(1)))
                    .thenThrow(new RuntimeException("DB error"));

            // org 2: succeeds
            when(contractsRepository.findExpiringContractsByOrg(
                    today, today.plusDays(30), uid(2)))
                    .thenReturn(List.of(contract("C-002", "Rossi S.r.l.", today.plusDays(5))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(2), "ADMIN"))
                    .thenReturn(List.of(admin("admin2@test.com")));

            weeklyDigestService.sendWeeklyDigests();

            // Org 2 email should still be sent despite org 1 failing
            verify(emailService, times(1)).sendEmail(anyString(), anyString(), anyString());
        }
    }

    @Nested
    @DisplayName("Each responsabile, only their contracts")
    class ManagersDigest {

        private Users managerUser(UUID managerId, String email) {
            Managers m = new Managers();
            m.setId(managerId);
            m.setEmail(email);
            Users u = new Users();
            u.setManager(m);
            return u;
        }

        private Contracts assignedTo(String number, UUID managerId, LocalDate endDate) {
            Contracts c = contract(number, "Fornitore " + number, endDate);
            Managers m = new Managers();
            m.setId(managerId);
            c.setManager(m);
            return c;
        }

        @Test
        @DisplayName("sends a responsabile only the contracts assigned to them, and nothing to one with none expiring")
        void sendsEachManagerTheirOwn() {
            Organization o = org(uid(7));
            LocalDate today = LocalDate.now();
            when(contractsRepository.findExpiringContractsByOrg(today, today.plusDays(30), uid(7))).thenReturn(List.of(
                    assignedTo("GIO-1", uid(21), today.plusDays(5)),
                    assignedTo("ANNA-1", uid(22), today.plusDays(9))));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(7), "ADMIN")).thenReturn(List.of());
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(7), "MANAGER")).thenReturn(List.of(
                    managerUser(uid(21), "giorgio@acme.example"),
                    managerUser(uid(23), "luca@acme.example")));

            int sent = weeklyDigestService.sendDigestForOrg(o);

            assertThat(sent).isEqualTo(1);
            org.mockito.ArgumentCaptor<String> body = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(emailService).sendEmail(eq("giorgio@acme.example"), eq("[BCM] Riepilogo settimanale — 1 contratto in scadenza"), body.capture());
            assertThat(body.getValue()).contains("I tuoi contratti questa settimana").contains("GIO-1").doesNotContain("ANNA-1");
            verify(emailService, never()).sendEmail(eq("luca@acme.example"), anyString(), anyString());
        }
    }

    @Nested
    @DisplayName("The table")
    class Table {

        @Test
        @DisplayName("calls the other party Controparte: a supplier is not a customer")
        void saysControparte() {
            String html = weeklyDigestService.buildHtmlBody("Acme", LocalDate.now(),
                    List.of(contract("C-1", "Impianti S.r.l.", LocalDate.now().plusDays(3))));

            assertThat(html).contains("<th>Controparte</th>").doesNotContain("<th>Cliente</th>");
        }

        @Test
        @DisplayName("counts whole days across a month end: 29 days away is not urgent")
        void countsWholeDays() {
            LocalDate today = LocalDate.of(2026, 11, 30);
            String html = weeklyDigestService.buildHtmlBody("Acme", today,
                    List.of(contract("C-2", "Rossi", LocalDate.of(2026, 12, 29))));

            assertThat(html).doesNotContain("class='badge-urgent'").contains("class='badge-normal'")
                    .doesNotContain("Contratti critici");
        }
    }
}
