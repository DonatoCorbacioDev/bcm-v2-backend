package com.donatodev.bcm_backend.mapper;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import com.donatodev.bcm_backend.dto.ContractDTO;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.repository.BusinessAreasRepository;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.FinancialTypesRepository;
import com.donatodev.bcm_backend.repository.ManagersRepository;

/**
 * Tacit renewal terms: the last day to give notice is derived from the end
 * date and the notice period, only when the contract states both, and the
 * terms are never kept for a contract that doesn't renew tacitly.
 */
@DisplayName("Contract tacit renewal terms")
class ContractRenewalTermsTest {

    private final ContractMapper mapper = new ContractMapper(
            Mockito.mock(BusinessAreasRepository.class),
            Mockito.mock(ManagersRepository.class),
            Mockito.mock(CounterpartiesRepository.class),
            Mockito.mock(FinancialTypesRepository.class),
            Mockito.mock(CounterpartyMapper.class));

    private static Contracts contract(Boolean autoRenew, Integer noticeDays, Integer renewalMonths, LocalDate endDate) {
        return Contracts.builder()
                .id(uid(1)).contractNumber("MAN-1").status(ContractStatus.ACTIVE)
                .startDate(endDate.minusYears(1)).endDate(endDate)
                .autoRenew(autoRenew).noticeDays(noticeDays).renewalMonths(renewalMonths)
                .build();
    }

    @Test
    @DisplayName("31 December with 90 days of notice: the last day to give notice is 2 October")
    void deadlineIsEndDateMinusNotice() {
        Contracts c = contract(true, 90, 12, LocalDate.of(2026, Month.DECEMBER, 31));

        assertEquals(LocalDate.of(2026, Month.OCTOBER, 2), c.noticeDeadline());
        assertTrue(c.renewsTacitly());
    }

    @ParameterizedTest(name = "end {0}, {1} months of notice: last day {2}")
    @CsvSource({
            "2027-10-31, 3, 2027-07-31",
            "2027-05-31, 3, 2027-02-28",
            "2028-05-31, 3, 2028-02-29",
            "2027-12-31, 1, 2027-11-30"
    })
    @DisplayName("A notice in months counts calendar months, as the public calculator does, not 30 days a month")
    void noticeInMonthsCountsCalendarMonths(LocalDate end, int months, LocalDate expected) {
        Contracts c = contract(true, null, 12, end);
        c.setNoticeMonths(months);

        assertEquals(expected, c.noticeDeadline());
    }

    @Test
    @DisplayName("Writes the notice in the unit the contract states it, in the singular for one")
    void noticeAsWritten() {
        Contracts c = contract(true, 1, 12, LocalDate.of(2027, Month.OCTOBER, 31));
        assertEquals("1 giorno", c.noticeAsWritten());
        c.setNoticeDays(90);
        assertEquals("90 giorni", c.noticeAsWritten());
        c.setNoticeMonths(1);
        assertEquals("1 mese", c.noticeAsWritten());
        c.setNoticeMonths(3);
        assertEquals("3 mesi", c.noticeAsWritten());
        assertNull(contract(true, null, 12, LocalDate.of(2027, Month.OCTOBER, 31)).noticeAsWritten());
    }

    @Test
    @DisplayName("31 October with 3 months: 31 July, where 90 days gave 2 August (the case the review reproduced)")
    void monthsAndNinetyDaysDiffer() {
        Contracts inMonths = contract(true, null, 12, LocalDate.of(2027, Month.OCTOBER, 31));
        inMonths.setNoticeMonths(3);
        Contracts inDays = contract(true, 90, 12, LocalDate.of(2027, Month.OCTOBER, 31));

        assertEquals(LocalDate.of(2027, Month.JULY, 31), inMonths.noticeDeadline());
        assertEquals(LocalDate.of(2027, Month.AUGUST, 2), inDays.noticeDeadline());
    }

    @Test
    @DisplayName("Saves a notice in months in place of the days, and carries it in the DTO")
    void monthsReplaceDays() {
        Contracts c = contract(true, 90, 12, LocalDate.of(2027, Month.OCTOBER, 31));
        ContractDTO update = new ContractDTO(uid(1), uid(1), null, "MAN-1", null, null, ContractStatus.ACTIVE,
                c.getStartDate(), c.getEndDate(), uid(1), null, null, null, null, null, null, null, null, null,
                true, 90, 12, null, null, null, 3);

        mapper.applyRenewalTerms(c, update);

        assertEquals(3, c.getNoticeMonths());
        assertNull(c.getNoticeDays());
        assertEquals(3, mapper.toDTO(c).noticeMonths());
        assertEquals(LocalDate.of(2027, Month.JULY, 31), mapper.toDTO(c).noticeDeadline());
    }

    @ParameterizedTest(name = "autoRenew={0}, noticeDays={1}: no deadline")
    @CsvSource({ ",", "false, 90", "true," })
    @DisplayName("Has no deadline unless it renews tacitly with a stated notice period")
    void noDeadlineWithoutBothTerms(Boolean autoRenew, Integer noticeDays) {
        assertNull(contract(autoRenew, noticeDays, 12, LocalDate.of(2026, Month.DECEMBER, 31)).noticeDeadline());
    }

    @Test
    @DisplayName("Can't be renewed automatically when the renewal length isn't stated")
    void doesNotRenewWithoutLength() {
        assertFalse(contract(true, 90, null, LocalDate.of(2026, Month.DECEMBER, 31)).renewsTacitly());
    }

    @Test
    @DisplayName("Exposes the deadline and the days left to it in the DTO")
    void dtoCarriesTheDeadline() {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        ContractDTO dto = mapper.toDTO(contract(true, 90, 12, today.plusDays(120)));

        assertEquals(today.plusDays(30), dto.noticeDeadline());
        assertEquals(30, dto.daysUntilNoticeDeadline());
        assertEquals(true, dto.autoRenew());
        assertEquals(90, dto.noticeDays());
        assertEquals(12, dto.renewalMonths());
    }

    @Test
    @DisplayName("Counts no days to the deadline for a contract that isn't active")
    void noCountdownWhenNotActive() {
        Contracts c = contract(true, 90, 12, LocalDate.now(ZoneId.systemDefault()).plusDays(120));
        c.setStatus(ContractStatus.CANCELLED);

        ContractDTO dto = mapper.toDTO(c);

        assertEquals(c.noticeDeadline(), dto.noticeDeadline());
        assertNull(dto.daysUntilNoticeDeadline());
    }

    @Test
    @DisplayName("Keeps existing contracts as 'not stated': all terms null, no deadline")
    void existingContractsStayNotStated() {
        ContractDTO dto = mapper.toDTO(contract(null, null, null, LocalDate.of(2026, Month.DECEMBER, 31)));

        assertNull(dto.autoRenew());
        assertNull(dto.noticeDeadline());
        assertNull(dto.daysUntilNoticeDeadline());
    }

    @Test
    @DisplayName("Clears notice and renewal length when the contract doesn't renew tacitly")
    void clearsTermsThatDontApply() {
        Contracts c = contract(true, 90, 12, LocalDate.of(2026, Month.DECEMBER, 31));
        ContractDTO update = new ContractDTO(uid(1), uid(1), null, "MAN-1", null, null, ContractStatus.ACTIVE,
                c.getStartDate(), c.getEndDate(), uid(1), null, null, null, null, null, null, null, null, null,
                false, 90, 12, null, null);

        mapper.applyRenewalTerms(c, update);

        assertEquals(false, c.getAutoRenew());
        assertNull(c.getNoticeDays());
        assertNull(c.getNoticeMonths());
        assertNull(c.getRenewalMonths());
    }

    @Test
    @DisplayName("Ignores the read-only deadline sent by a client: it is always recomputed")
    void deadlineFromClientIsIgnored() {
        Contracts c = contract(null, null, null, LocalDate.of(2026, Month.DECEMBER, 31));
        ContractDTO update = new ContractDTO(uid(1), uid(1), null, "MAN-1", null, null, ContractStatus.ACTIVE,
                c.getStartDate(), c.getEndDate(), uid(1), null, null, null, null, null, null, null, null, null,
                true, 30, 12, LocalDate.of(2020, Month.JANUARY, 1), 999);

        mapper.applyRenewalTerms(c, update);

        assertEquals(LocalDate.of(2026, Month.DECEMBER, 1), c.noticeDeadline());
    }
}
