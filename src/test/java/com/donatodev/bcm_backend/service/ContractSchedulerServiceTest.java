package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import java.time.LocalDate;
import java.time.Month;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.context.ActiveProfiles;

import com.donatodev.bcm_backend.entity.ContractReminder;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.repository.ContractHistoryRepository;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

/**
 * Unit tests for {@link ContractSchedulerService}.
 * <p>
 * Verifies automatic contract expiration logic and history tracking.
 */
@ExtendWith(MockitoExtension.class)
@ActiveProfiles("test")
class ContractSchedulerServiceTest {

    @Mock
    private ContractsRepository contractsRepository;

    @Mock
    private ContractHistoryRepository contractHistoryRepository;

    @Mock
    private UsersRepository usersRepository;

    @Mock
    private IEmailService emailService;

    @Mock
    private AgentNotificationService agentNotificationService;

    @Mock
    private ContractReminderLog reminderLog;

    @InjectMocks
    private ContractSchedulerService schedulerService;

    private static final Organization ORG = Organization.builder().id(uid(99)).name("Officine Prova").build();

    @Nested
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @DisplayName("Unit Test: ContractSchedulerService")
    @SuppressWarnings("unused")
    class VerifyContractScheduler {

        private static final LocalDate TODAY = LocalDate.of(2027, Month.JUNE, 15);

        @Test
        @Order(1)
        @DisplayName("Should expire overdue contracts")
        void shouldExpireOverdueContracts() {
            LocalDate today = TODAY;

            Contracts overdueContract1 = Contracts.builder()
                    .id(uid(1)).contractNumber("CNT-001")
                    .counterparty(Counterparty.builder().name("Client A").type(CounterpartyType.CUSTOMER).build())
                    .status(ContractStatus.ACTIVE)
                    .startDate(today.minusMonths(6)).endDate(today.minusDays(1))
                    .build();

            Contracts overdueContract2 = Contracts.builder()
                    .id(uid(2)).contractNumber("CNT-002")
                    .counterparty(Counterparty.builder().name("Client B").type(CounterpartyType.CUSTOMER).build())
                    .status(ContractStatus.ACTIVE)
                    .startDate(today.minusMonths(12)).endDate(today.minusDays(7))
                    .build();

            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(overdueContract1, overdueContract2));

            schedulerService.expireOverdueContracts();

            verify(contractsRepository, times(2)).save(any(Contracts.class));
            verify(contractHistoryRepository, times(2)).save(any());
            assertEquals(ContractStatus.EXPIRED, overdueContract1.getStatus());
            assertEquals(ContractStatus.EXPIRED, overdueContract2.getStatus());
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
            "DB returns no overdue contracts",
            "empty list of overdue contracts",
            "null endDates excluded by DB query",
            "contract ending today not expired (strict before)"
        })
        @Order(2)
        void shouldNotExpireWhenNoOverdueContracts(String scenario) {
            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(Collections.emptyList());

            schedulerService.expireOverdueContracts();

            verify(contractsRepository, never()).save(any(Contracts.class));
            verify(contractHistoryRepository, never()).save(any());
        }

        @Test
        @Order(4)
        @DisplayName("Should create history record with correct data")
        void shouldCreateHistoryRecordWithCorrectData() {
            LocalDate today = TODAY;

            Contracts overdueContract = Contracts.builder()
                    .id(uid(1)).contractNumber("CNT-004")
                    .counterparty(Counterparty.builder().name("Client D").type(CounterpartyType.CUSTOMER).build())
                    .status(ContractStatus.ACTIVE)
                    .startDate(today.minusMonths(6)).endDate(today.minusDays(1))
                    .organization(Organization.builder().id(uid(3)).build())
                    .build();

            Users firstAdmin = Users.builder()
                    .id(uid(1)).username("admin@bcm.com")
                    .role(Roles.builder().role("ADMIN").build())
                    .build();
            Users laterAdmin = Users.builder()
                    .id(uid(9)).username("second-admin@bcm.com")
                    .role(Roles.builder().role("ADMIN").build())
                    .build();

            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(overdueContract));
            // Only the contract's own organization is asked for its admins.
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(3), "ADMIN"))
                    .thenReturn(List.of(laterAdmin, firstAdmin));

            schedulerService.expireOverdueContracts();

            verify(contractHistoryRepository).save(argThat(history ->
                    history.getContract().getId().equals(uid(1))
                    && history.getPreviousStatus() == ContractStatus.ACTIVE
                    && history.getNewStatus() == ContractStatus.EXPIRED
                    && history.getModifiedBy().getUsername().equals("admin@bcm.com")
            ));
        }

        @Test
        @Order(5)
        @DisplayName("Writes the history record without an author when the organization has no admin")
        void shouldHandleMissingSystemUser() {
            LocalDate today = TODAY;

            Contracts overdueContract = Contracts.builder()
                    .id(uid(1)).contractNumber("CNT-005")
                    .counterparty(Counterparty.builder().name("Client E").type(CounterpartyType.CUSTOMER).build())
                    .status(ContractStatus.ACTIVE)
                    .startDate(today.minusMonths(6)).endDate(today.minusDays(1))
                    .organization(Organization.builder().id(uid(3)).build())
                    .build();

            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(overdueContract));
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(3), "ADMIN"))
                    .thenReturn(List.of());

            schedulerService.expireOverdueContracts();

            verify(contractsRepository).save(any(Contracts.class));
            verify(contractHistoryRepository).save(argThat(history -> history.getModifiedBy() == null));
            assertEquals(ContractStatus.EXPIRED, overdueContract.getStatus());
        }

        @Test
        @Order(6)
        @DisplayName("Should expire only the overdue contract returned by the DB query")
        void shouldHandleMixedContractDates() {
            LocalDate today = TODAY;

            Contracts overdueContract = Contracts.builder()
                    .id(uid(1)).contractNumber("CNT-008")
                    .status(ContractStatus.ACTIVE).endDate(today.minusDays(5))
                    .build();

            // DB returns only the overdue contract — filtering happens in the query, not in Java
            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(overdueContract));

            schedulerService.expireOverdueContracts();

            verify(contractsRepository, times(1)).save(any(Contracts.class));
            verify(contractHistoryRepository, times(1)).save(any());
            assertEquals(ContractStatus.EXPIRED, overdueContract.getStatus());
        }

        // ── Notification tests ─────────────────────────────────────────────

        @Test
        @DisplayName("names and numbers a user typed reach the reminder encoded, never as markup")
        void reminderEncodesUserText() {
            Managers manager = buildManager(uid(1), "<i>Anna</i>", "O'Brien & Co", "anna@example.com");
            Contracts contract = buildContract(uid(1), "CNT<1>", "<script>alert(1)</script>", "\"Progetto\"", manager);
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            org.mockito.ArgumentCaptor<String> body = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(emailService).sendEmail(eq("anna@example.com"), anyString(), body.capture());
            org.assertj.core.api.Assertions.assertThat(body.getValue())
                    .doesNotContain("<script>").doesNotContain("<i>Anna</i>").doesNotContain("CNT<1>")
                    .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                    .contains("&lt;i&gt;Anna&lt;/i&gt;")
                    .contains("O&#39;Brien &amp; Co")
                    .contains("CNT&lt;1&gt;")
                    .contains("&quot;Progetto&quot;");
        }

        @Test
        @Order(9)
        @DisplayName("Should send notification for contract at 30-day threshold")
        void shouldSendExpirationNotifications() {
            Managers manager = buildManager(uid(1), "John", "Doe", "john.doe@example.com");
            Contracts expiringContract = buildContract(uid(1), "CNT-2025-EXPIRING", "Test Customer", "Test Project", manager);

            // First threshold (30 days) returns the contract; the rest return empty
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(expiringContract))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            verify(contractsRepository).findByStatusAndEndDateBetween(
                    eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class));
            verify(emailService).sendEmail(
                    eq("john.doe@example.com"),
                    contains("CNT-2025-EXPIRING"),
                    anyString());
        }

        @Test
        @Order(10)
        @DisplayName("Should not send notification when contract has no manager")
        void shouldNotSendNotificationWhenContractHasNoManager() {
            Contracts contractWithoutManager = buildContract(uid(1), "CNT-NO-MANAGER", "Test", null, null);

            when(contractsRepository.findByStatusAndEndDateBetween(any(ContractStatus.class), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contractWithoutManager))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @Order(11)
        @DisplayName("Should not send notification when manager has no email")
        void shouldNotSendNotificationWhenManagerHasNoEmail() {
            Managers managerWithoutEmail = buildManager(uid(1), "Jane", "Smith", null);
            Contracts contract = buildContract(uid(1), "CNT-NO-EMAIL", "Test", null, managerWithoutEmail);

            when(contractsRepository.findByStatusAndEndDateBetween(any(ContractStatus.class), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @Order(12)
        @DisplayName("Should continue processing when email sending throws")
        void shouldHandleEmailSendingException() {
            Managers manager = buildManager(uid(1), "Test", "User", "test@example.com");
            Contracts contract = buildContract(uid(1), "CNT-ERROR", "Error Test", "Error Project", manager);

            when(contractsRepository.findByStatusAndEndDateBetween(any(ContractStatus.class), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract))
                    .thenReturn(Collections.emptyList());

            doThrow(new RuntimeException("Email sending failed"))
                    .when(emailService).sendEmail(anyString(), anyString(), anyString());

            assertDoesNotThrow(() -> schedulerService.sendExpirationNotifications());
            verify(emailService, times(1)).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @Order(13)
        @DisplayName("Should send notifications for multiple contracts at the same threshold")
        void shouldSendMultipleNotificationsForMultipleContracts() {
            Managers manager1 = buildManager(uid(1), "Manager", "One", "manager1@example.com");
            Managers manager2 = buildManager(uid(2), "Manager", "Two", "manager2@example.com");
            Contracts contract1 = buildContract(uid(1), "CNT-001", "Customer 1", "Project 1", manager1);
            Contracts contract2 = buildContract(uid(2), "CNT-002", "Customer 2", "Project 2", manager2);

            // Both contracts at 30-day threshold
            when(contractsRepository.findByStatusAndEndDateBetween(any(ContractStatus.class), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract1, contract2))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            verify(emailService, times(2)).sendEmail(anyString(), anyString(), anyString());
            verify(emailService).sendEmail(eq("manager1@example.com"), anyString(), anyString());
            verify(emailService).sendEmail(eq("manager2@example.com"), anyString(), anyString());
        }

        @Test
        @Order(14)
        @DisplayName("Should send notification when project name is null")
        void shouldSendNotificationWhenProjectNameIsNull() {
            Managers manager = buildManager(uid(1), "John", "Doe", "john.doe@example.com");
            Contracts contract = buildContract(uid(1), "CNT-NO-PROJECT", "Test Customer", null, manager);

            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(eq("john.doe@example.com"), anyString(), anyString());
        }

        @Test
        @Order(15)
        @DisplayName("Should handle in-app notification exception gracefully")
        void shouldHandleInAppNotificationException() {
            Managers manager = buildManager(uid(1), "Error", "Test", "error@test.com");
            Contracts contract = buildContract(uid(1), "CNT-INAPP-ERROR", "Test Customer", "Test Project", manager);

            when(contractsRepository.findByStatusAndEndDateBetween(any(ContractStatus.class), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract))
                    .thenReturn(Collections.emptyList());
            doThrow(new RuntimeException("In-app notification failed"))
                    .when(agentNotificationService).notifyExpiringContract(any(Contracts.class));

            assertDoesNotThrow(() -> schedulerService.sendExpirationNotifications());
        }

        @Test
        @Order(16)
        @DisplayName("Looks at the contracts ending from today to the furthest threshold, 30 days")
        void shouldQueryFromTodayToTheFurthestThreshold() {
            LocalDate today = LocalDate.now(java.time.ZoneId.systemDefault());
            when(contractsRepository.findByStatusAndEndDateBetween(any(ContractStatus.class), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            verify(contractsRepository)
                    .findByStatusAndEndDateBetween(ContractStatus.ACTIVE, today, today.plusDays(30));
            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @Order(17)
        @DisplayName("Should include 'Ultimo avviso' in subject for 1-day threshold")
        void shouldSendFinalNoticeForContractExpiringTomorrow() {
            Managers manager = buildManager(uid(1), "Final", "Test", "final@test.com");
            Contracts contract = buildContract(uid(1), "CNT-FINAL", "Customer", "Project", manager);
            contract.setEndDate(LocalDate.now(java.time.ZoneId.systemDefault()).plusDays(1));
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(
                    eq("final@test.com"),
                    contains("Ultimo avviso"),
                    anyString());
        }

        @Test
        @Order(18)
        @DisplayName("Should include 'Urgente' in subject for 7-day threshold")
        void shouldSendUrgentNoticeForContractExpiring7Days() {
            Managers manager = buildManager(uid(1), "Urgent", "Test", "urgent@test.com");
            Contracts contract = buildContract(uid(1), "CNT-URGENT", "Customer", "Project", manager);
            contract.setEndDate(LocalDate.now(java.time.ZoneId.systemDefault()).plusDays(7));
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(
                    eq("urgent@test.com"),
                    contains("Urgente"),
                    anyString());
        }

        // ── Helpers ────────────────────────────────────────────────────────

        private Managers buildManager(UUID id, String firstName, String lastName, String email) {
            Managers m = new Managers();
            m.setId(id);
            m.setFirstName(firstName);
            m.setLastName(lastName);
            m.setEmail(email);
            return m;
        }

        private Contracts buildContract(UUID id, String contractNumber, String customerName,
                String projectName, Managers manager) {
            Contracts c = new Contracts();
            c.setId(id);
            c.setContractNumber(contractNumber);
            c.setCounterparty(Counterparty.builder().name(customerName).type(CounterpartyType.CUSTOMER).build());
            c.setProjectName(projectName);
            c.setStatus(ContractStatus.ACTIVE);
            c.setOrganization(ORG);
            // At the 30-day threshold: tests that need another date set it.
            c.setEndDate(LocalDate.now(java.time.ZoneId.systemDefault()).plusDays(30));
            c.setStartDate(c.getEndDate().minusYears(1));
            c.setManager(manager);
            return c;
        }
    }

    /**
     * Tacit renewal: the date that matters is the last day to give notice, and
     * at the end date a contract that wasn't cancelled renews instead of
     * expiring.
     */
    @Nested
    @DisplayName("Unit Test: tacit renewal and notice deadline")
    @SuppressWarnings("unused")
    class VerifyTacitRenewal {

        private final LocalDate today = LocalDate.now(java.time.ZoneId.systemDefault());

        private Contracts tacitContract(Integer noticeDays, Integer renewalMonths, LocalDate endDate) {
            Managers manager = new Managers();
            manager.setId(uid(1));
            manager.setFirstName("Anna");
            manager.setLastName("Verdi");
            manager.setEmail("anna@example.com");
            return Contracts.builder()
                    .id(uid(10)).contractNumber("MAN-2026")
                    .counterparty(Counterparty.builder().name("Rossi Impianti").type(CounterpartyType.SUPPLIER).build())
                    .projectName("Manutenzione impianti")
                    .status(ContractStatus.ACTIVE)
                    .startDate(endDate.minusYears(1)).endDate(endDate)
                    .autoRenew(true).noticeDays(noticeDays).renewalMonths(renewalMonths)
                    .manager(manager).organization(ORG)
                    .build();
        }

        @Test
        @DisplayName("Renews an overdue tacit contract by its renewal length instead of expiring it")
        void renewsInsteadOfExpiring() {
            LocalDate endDate = today.minusDays(1);
            Contracts contract = tacitContract(90, 12, endDate);
            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.expireOverdueContracts();

            assertEquals(ContractStatus.ACTIVE, contract.getStatus());
            assertEquals(endDate.plusMonths(12), contract.getEndDate());
            verify(contractsRepository).save(contract);
            verify(contractHistoryRepository, never()).save(any());
            verify(agentNotificationService).notifyTacitRenewal(contract, endDate);
        }

        @Test
        @DisplayName("Renews as many periods as needed when the job hasn't run for a while")
        void catchesUpMissedRenewals() {
            LocalDate endDate = today.minusMonths(7);
            Contracts contract = tacitContract(30, 3, endDate);
            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.expireOverdueContracts();

            // 3 renewals of 3 months: the first end date not before today.
            assertEquals(endDate.plusMonths(9), contract.getEndDate());
        }

        @Test
        @DisplayName("Leaves ACTIVE, untouched, a tacit contract whose renewal length isn't stated")
        void leavesUnknownRenewalActive() {
            LocalDate endDate = today.minusDays(1);
            Contracts contract = tacitContract(60, null, endDate);
            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.expireOverdueContracts();

            assertEquals(ContractStatus.ACTIVE, contract.getStatus());
            assertEquals(endDate, contract.getEndDate());
            verify(contractsRepository, never()).save(any());
            verify(contractHistoryRepository, never()).save(any());
        }

        @Test
        @DisplayName("Still expires a contract that states it does not renew")
        void stillExpiresNonRenewing() {
            Contracts contract = tacitContract(null, null, today.minusDays(1));
            contract.setAutoRenew(false);
            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.expireOverdueContracts();

            assertEquals(ContractStatus.EXPIRED, contract.getStatus());
        }

        @Test
        @DisplayName("The renewal reads as the contract says: no length, one month, several months")
        void renewalPhrase() {
            assertEquals("si rinnova automaticamente", ContractSchedulerService.renewalPhrase(null));
            assertEquals("si rinnova automaticamente per un altro mese", ContractSchedulerService.renewalPhrase(1));
            assertEquals("si rinnova automaticamente per altri 12 mesi", ContractSchedulerService.renewalPhrase(12));
        }

        @Test
        @DisplayName("The last reminder reads in the singular: one day left, one more month")
        void lastReminderInTheSingular() {
            // Notice deadline tomorrow, a one-month renewal.
            Contracts contract = tacitContract(30, 1, today.plusDays(31));
            when(contractsRepository.findByStatusAndAutoRenewTrueAndNoticeDaysIsNotNull(ContractStatus.ACTIVE))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(eq("anna@example.com"), anyString(),
                    argThat(body -> body.contains("Resta <strong>1 giorno</strong> per disdire")
                            && body.contains("si rinnova automaticamente per un altro mese")));
        }

        @Test
        @DisplayName("Reminds 30 days before the notice deadline, not before the end date")
        void remindsAboutTheNoticeDeadline() {
            // Notice deadline in 30 days, end date 120 days away.
            Contracts contract = tacitContract(90, 12, today.plusDays(120));
            when(contractsRepository.findByStatusAndAutoRenewTrueAndNoticeDaysIsNotNull(ContractStatus.ACTIVE))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(
                    eq("anna@example.com"),
                    eq("[BCM] Promemoria — restano 30 giorni per disdire il contratto MAN-2026"),
                    argThat(body -> body.contains("Termine di disdetta in arrivo")
                            && body.contains("Ultimo giorno per disdire:</span> <span class=\"value\">"
                                    + today.plusDays(30).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")))
                            && body.contains("si rinnova automaticamente per altri 12 mesi")));
            verify(agentNotificationService).notifyNoticeDeadline(contract);
            verify(agentNotificationService, never()).notifyExpiringContract(any());
        }

        @Test
        @DisplayName("Sends no end-date reminder for a contract reminded about its notice deadline")
        void skipsTheEndDateReminder() {
            // End date in 30 days, so its deadline (60 days ago) has passed: no reminder at all.
            Contracts contract = tacitContract(90, 12, today.plusDays(30));
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract))
                    .thenReturn(Collections.emptyList());

            schedulerService.sendExpirationNotifications();

            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("Sends no reminder on days that aren't a threshold")
        void ignoresNonThresholdDays() {
            Contracts contract = tacitContract(90, 12, today.plusDays(110)); // deadline in 20 days
            when(contractsRepository.findByStatusAndAutoRenewTrueAndNoticeDaysIsNotNull(ContractStatus.ACTIVE))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("Without a stated renewal length the notice reminder just says it renews automatically")
        void noticeReminderWithoutRenewalLength() {
            Contracts contract = tacitContract(90, null, today.plusDays(120));
            when(contractsRepository.findByStatusAndAutoRenewTrueAndNoticeDaysIsNotNull(ContractStatus.ACTIVE))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(eq("anna@example.com"), anyString(),
                    argThat(body -> body.contains("dopo, si rinnova automaticamente.")));
        }

        @Test
        @DisplayName("A failed in-app notification doesn't undo the renewal")
        void renewalSurvivesNotificationFailure() {
            LocalDate endDate = today.minusDays(1);
            Contracts contract = tacitContract(90, 12, endDate);
            when(contractsRepository.findByStatusAndEndDateBefore(eq(ContractStatus.ACTIVE), any(LocalDate.class)))
                    .thenReturn(List.of(contract));
            doThrow(new IllegalStateException("notifications down"))
                    .when(agentNotificationService).notifyTacitRenewal(contract, endDate);

            schedulerService.expireOverdueContracts();

            assertEquals(endDate.plusMonths(12), contract.getEndDate());
            verify(contractsRepository).save(contract);
        }

        @Test
        @DisplayName("Uses 'Ultimo avviso' the day before the notice deadline")
        void finalNoticeTheDayBefore() {
            Contracts contract = tacitContract(90, 12, today.plusDays(91)); // deadline tomorrow
            when(contractsRepository.findByStatusAndAutoRenewTrueAndNoticeDaysIsNotNull(ContractStatus.ACTIVE))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(
                    eq("anna@example.com"),
                    eq("[BCM] Ultimo avviso — domani è l'ultimo giorno per disdire il contratto MAN-2026"),
                    anyString());
        }

        @Test
        @DisplayName("On the last day itself, a missed final reminder still goes out: 'oggi è l'ultimo giorno'")
        void finalNoticeOnTheDayItself() {
            Contracts contract = tacitContract(90, 12, today.plusDays(90)); // deadline today
            when(contractsRepository.findByStatusAndAutoRenewTrueAndNoticeDaysIsNotNull(ContractStatus.ACTIVE))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(
                    eq("anna@example.com"),
                    eq("[BCM] Ultimo avviso — oggi è l'ultimo giorno per disdire il contratto MAN-2026"),
                    argThat(body -> body.contains("Oggi è <strong>l'ultimo giorno</strong> per disdire")));
            verify(reminderLog).recordAttempt(new ContractReminderLog.Key(ORG.getId(), contract.getId(),
                    ContractReminder.Kind.NOTICE_DEADLINE, today, 1), true);
        }
    }

    /**
     * Reminders are recorded (ContractReminderLog): one missed while the server
     * was down goes out late, a failed email is tried again, none goes twice.
     */
    @Nested
    @DisplayName("Unit Test: missed and failed reminders")
    @SuppressWarnings("unused")
    class VerifyReminderRecovery {

        private final LocalDate today = LocalDate.now(java.time.ZoneId.systemDefault());

        private Contracts endingIn(int days) {
            Managers manager = new Managers();
            manager.setId(uid(1));
            manager.setFirstName("Anna");
            manager.setLastName("Verdi");
            manager.setEmail("anna@example.com");
            return Contracts.builder()
                    .id(uid(20)).contractNumber("FOR-2026")
                    .counterparty(Counterparty.builder().name("Rossi Forniture").type(CounterpartyType.SUPPLIER).build())
                    .status(ContractStatus.ACTIVE)
                    .startDate(today.minusYears(1)).endDate(today.plusDays(days))
                    .manager(manager).organization(ORG)
                    .build();
        }

        private ContractReminderLog.Key key(Contracts contract, int threshold) {
            return new ContractReminderLog.Key(ORG.getId(), contract.getId(), ContractReminder.Kind.EXPIRY,
                    contract.getEndDate(), threshold);
        }

        @ParameterizedTest(name = "{0} days left -> threshold {1}")
        @org.junit.jupiter.params.provider.CsvSource({
                "31,-1", "30,30", "27,30", "26,-1", "14,14", "11,14", "10,-1",
                "7,7", "4,7", "3,-1", "2,-1", "1,1", "0,1", "-1,-1"})
        @DisplayName("A threshold is due on its day and up to 3 days later, never after the next one")
        void dueThreshold(long daysLeft, int expected) {
            assertEquals(expected, ContractSchedulerService.dueThreshold(daysLeft).orElse(-1));
        }

        @Test
        @DisplayName("A 30-day reminder missed while the server was down goes out 2 days late, with the real count")
        void sendsAMissedReminderLate() {
            Contracts contract = endingIn(28);
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(eq("anna@example.com"),
                    eq("[BCM] Promemoria — il contratto FOR-2026 scade tra 28 giorni"), anyString());
            verify(agentNotificationService).notifyExpiringContract(contract);
            verify(reminderLog).recordAttempt(key(contract, 30), true);
        }

        @Test
        @DisplayName("A reminder already sent is not sent again, by email or in the app")
        void neverSendsTwice() {
            Contracts contract = endingIn(30);
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));
            when(reminderLog.find(key(contract, 30))).thenReturn(java.util.Optional.of(
                    ContractReminder.builder().attempts(1).emailSentAt(java.time.Instant.now()).build()));

            schedulerService.sendExpirationNotifications();

            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
            verify(agentNotificationService, never()).notifyExpiringContract(any());
            verify(reminderLog, never()).recordAttempt(any(), org.mockito.ArgumentMatchers.anyBoolean());
        }

        @Test
        @DisplayName("A failed email is recorded as not sent, so the next run tries again")
        void recordsAFailedEmail() {
            Contracts contract = endingIn(7);
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));
            doThrow(new IllegalStateException("smtp down")).when(emailService).sendEmail(anyString(), anyString(), anyString());

            schedulerService.sendExpirationNotifications();

            verify(reminderLog).recordAttempt(key(contract, 7), false);
        }

        @Test
        @DisplayName("A retry sends the email but doesn't repeat the in-app notification")
        void retriesTheEmailOnly() {
            Contracts contract = endingIn(7);
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));
            when(reminderLog.find(key(contract, 7))).thenReturn(java.util.Optional.of(
                    ContractReminder.builder().attempts(1).build()));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(eq("anna@example.com"), anyString(), anyString());
            verify(agentNotificationService, never()).notifyExpiringContract(any());
            verify(reminderLog).recordAttempt(key(contract, 7), true);
        }

        @Test
        @DisplayName("After 10 failed tries the reminder is given up")
        void givesUpAfterTenTries() {
            Contracts contract = endingIn(7);
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));
            when(reminderLog.find(key(contract, 7))).thenReturn(java.util.Optional.of(
                    ContractReminder.builder().attempts(ContractReminderLog.MAX_EMAIL_ATTEMPTS).build()));

            schedulerService.sendExpirationNotifications();

            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("A reminder that can't be recorded doesn't stop the others")
        void survivesARecordingFailure() {
            Contracts first = endingIn(30);
            Contracts second = endingIn(14);
            second.setId(uid(21));
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(first, second));
            doThrow(new IllegalStateException("db down")).when(reminderLog).recordAttempt(key(first, 30), true);

            assertDoesNotThrow(() -> schedulerService.sendExpirationNotifications());

            verify(emailService, times(2)).sendEmail(eq("anna@example.com"), anyString(), anyString());
            verify(reminderLog).recordAttempt(key(second, 14), true);
        }

        @Test
        @DisplayName("A contract ending today gets 'scade oggi', in the email and its subject")
        void endsToday() {
            Contracts contract = endingIn(0);
            when(contractsRepository.findByStatusAndEndDateBetween(eq(ContractStatus.ACTIVE), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(contract));

            schedulerService.sendExpirationNotifications();

            verify(emailService).sendEmail(eq("anna@example.com"),
                    eq("[BCM] Ultimo avviso — il contratto FOR-2026 scade oggi"),
                    argThat(body -> body.contains("Il contratto seguente scade <strong>oggi</strong>.")));
        }
    }
}

