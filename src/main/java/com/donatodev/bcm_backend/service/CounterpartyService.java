/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.UUID;
import java.time.LocalDate;
import java.time.Year;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import com.donatodev.bcm_backend.util.AuthenticatedUserUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.CounterpartyDTO;
import com.donatodev.bcm_backend.dto.CounterpartyInvoicingSummaryDTO;
import com.donatodev.bcm_backend.dto.VerifyCounterpartyIbanRequest;
import com.donatodev.bcm_backend.entity.Counterparty;
import com.donatodev.bcm_backend.entity.CounterpartyType;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.exception.CounterpartyNotFoundException;
import com.donatodev.bcm_backend.exception.DuplicateCounterpartyException;
import com.donatodev.bcm_backend.exception.StaleDataException;
import com.donatodev.bcm_backend.mapper.CounterpartyMapper;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.CounterpartiesRepository;
import com.donatodev.bcm_backend.repository.ElectronicInvoiceRepository;
import com.donatodev.bcm_backend.repository.FinancialValuesRepository;
import com.donatodev.bcm_backend.util.IbanValidator;
import com.donatodev.bcm_backend.validation.VatNumbers;

/**
 * Service class responsible for business logic related to counterparties.
 * <p>
 * Provides methods to retrieve, create, update, and delete counterparties,
 * plus a resolve-or-create lookup used by contract creation/import flows.
 */
@Service
public class CounterpartyService {

    /** An Italian VAT number written with its country prefix: "IT" and 11 digits. */
    private static final Pattern ITALIAN_WITH_PREFIX = Pattern.compile("^IT\\d{11}$");

    private static final String COUNTERPARTY_ID_PREFIX = "ID controparte ";
    private static final String NOT_FOUND_SUFFIX = " non trovata";

    private final CounterpartiesRepository counterpartiesRepository;
    private final CounterpartyMapper counterpartyMapper;
    private final ContractsRepository contractsRepository;
    private final ElectronicInvoiceRepository invoiceRepository;
    private final AuditLogService auditLogService;
    private final FinancialValuesRepository financialValuesRepository;
    private final CurrentUserResolver currentUserResolver;

    public CounterpartyService(CounterpartiesRepository counterpartiesRepository, CounterpartyMapper counterpartyMapper,
                                ContractsRepository contractsRepository, ElectronicInvoiceRepository invoiceRepository,
                                AuditLogService auditLogService, FinancialValuesRepository financialValuesRepository,
                                CurrentUserResolver currentUserResolver) {
        this.counterpartiesRepository = counterpartiesRepository;
        this.counterpartyMapper = counterpartyMapper;
        this.contractsRepository = contractsRepository;
        this.invoiceRepository = invoiceRepository;
        this.auditLogService = auditLogService;
        this.financialValuesRepository = financialValuesRepository;
        this.currentUserResolver = currentUserResolver;
    }

    public List<CounterpartyDTO> getAllCounterparties() {
        UUID orgId = TenantContext.require();
        List<Counterparty> counterparties = counterpartiesRepository.findAllByOrganizationId(orgId);
        return counterparties.stream().map(counterpartyMapper::toDTO).toList();
    }

    public CounterpartyDTO getCounterpartyById(UUID id) {
        return findCounterpartyInScope(id)
                .map(counterpartyMapper::toDTO)
                .orElseThrow(() -> new CounterpartyNotFoundException(COUNTERPARTY_ID_PREFIX + id + NOT_FOUND_SUFFIX));
    }

    /**
     * Contracted value vs. confirmed-invoiced-to-date for the current year.
     * Only {@code CONFIRMED} invoice matches count as invoiced. An administrator
     * sees the whole organization's figures; a manager only those of its own
     * contracts with the counterparty, as on the dashboard
     * ({@code ContractService#getInvoicingSummary}): a colleague's contracts it
     * cannot open must not reach it as totals either (security audit 2026-11-24).
     */
    public CounterpartyInvoicingSummaryDTO getInvoicingSummary(UUID id) {
        Counterparty counterparty = findCounterpartyInScope(id)
                .orElseThrow(() -> new CounterpartyNotFoundException(COUNTERPARTY_ID_PREFIX + id + NOT_FOUND_SUFFIX));

        UUID managerId = callerIsAdmin() ? null : callerManagerId();
        if (!callerIsAdmin() && managerId == null) {
            // A manager with no profile has no contracts: nothing to add up (fails closed).
            boolean comparable = isSupplier(counterparty);
            return new CounterpartyInvoicingSummaryDTO(counterparty.getId(), counterparty.getName(),
                    0, 0.0, 0.0, 0.0, 0L, null, 0.0, comparable);
        }

        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        int year = today.getYear();
        int activeContracts = managerId == null
                ? contractsRepository.countActiveContractsByCounterpartyId(id)
                : contractsRepository.countActiveContractsByCounterpartyIdAndManagerId(id, managerId);
        double contractedValue = managerId == null
                ? contractsRepository.sumActiveAnnualValueByCounterpartyId(id)
                : contractsRepository.sumActiveAnnualValueByCounterpartyIdAndManagerId(id, managerId);
        long invoiceCount = managerId == null
                ? invoiceRepository.countByContractCounterpartyId(id)
                : invoiceRepository.countByContractCounterpartyIdAndContractManagerId(id, managerId);
        LocalDate lastInvoiceDate = managerId == null
                ? invoiceRepository.findLastInvoiceDateByCounterpartyId(id)
                : invoiceRepository.findLastInvoiceDateByCounterpartyIdAndManagerId(id, managerId);

        // Only a supplier's invoices reach BCM (received FatturaPA), so only
        // for a supplier is "invoiced vs expected" meaningful. Expected and
        // invoiced cover the same period (January to this month), both IVA
        // esclusa: comparing the yearly contract value with the invoices so
        // far made a punctual supplier look -50% in June.
        boolean comparable = isSupplier(counterparty);
        double invoicedYtd = 0.0;
        double expectedYtd = 0.0;
        double variancePercent = 0.0;
        if (comparable) {
            invoicedYtd = (managerId == null
                    ? invoiceRepository.sumConfirmedInvoicedAmountByCounterpartyIdAndYear(id, year)
                    : invoiceRepository.sumConfirmedInvoicedAmountByCounterpartyIdAndManagerIdAndYear(id, managerId, year))
                    .doubleValue();
            expectedYtd = managerId == null
                    ? financialValuesRepository.sumCostByCounterpartyUpToMonth(id, year, today.getMonthValue())
                    : financialValuesRepository.sumCostByCounterpartyAndManagerUpToMonth(id, managerId, year,
                            today.getMonthValue());
            variancePercent = expectedYtd == 0 ? 0.0 : ((invoicedYtd - expectedYtd) / expectedYtd) * 100.0;
        }

        return new CounterpartyInvoicingSummaryDTO(
                counterparty.getId(), counterparty.getName(), activeContracts, contractedValue,
                invoicedYtd, variancePercent, invoiceCount, lastInvoiceDate, expectedYtd, comparable);
    }

    /** The role loaded from the database for this request (CustomUserDetailsService). */
    static boolean callerIsAdmin() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private UUID callerManagerId() {
        com.donatodev.bcm_backend.entity.Users caller = currentUserResolver.resolve();
        return caller.getManager() == null ? null : caller.getManager().getId();
    }

    /**
     * Finds a counterparty by ID, scoped to the current tenant when
     * {@link TenantContext} carries an organization ID.
     */
    Optional<Counterparty> findCounterpartyInScope(UUID id) {
        UUID orgId = TenantContext.require();
        return counterpartiesRepository.findByIdAndOrganizationId(id, orgId);
    }

    @Transactional
    public CounterpartyDTO createCounterparty(CounterpartyDTO dto) {
        UUID orgId = TenantContext.require();
        refuseDuplicateVatNumber(dto.vatNumber(), orgId, null);
        Counterparty counterparty = counterpartyMapper.toEntity(dto);
        // Creation must never merge an existing row selected by a client-supplied ID.
        counterparty.setId(null);
        Organization org = new Organization();
        org.setId(orgId);
        counterparty.setOrganization(org);
        counterparty = counterpartiesRepository.save(counterparty);
        return counterpartyMapper.toDTO(counterparty);
    }

    @Transactional
    public CounterpartyDTO updateCounterparty(UUID id, CounterpartyDTO dto) {
        Counterparty counterparty = findCounterpartyInScope(id)
                .orElseThrow(() -> new CounterpartyNotFoundException(COUNTERPARTY_ID_PREFIX + id + NOT_FOUND_SUFFIX));
        // Made from the version the user had open: refused if someone changed it since.
        StaleDataException.check(dto.version(), counterparty.getVersion());
        refuseDuplicateVatNumber(dto.vatNumber(), TenantContext.require(), id);

        counterparty.setName(dto.name());
        counterparty.setType(dto.type());
        counterparty.setVatNumber(dto.vatNumber());
        counterparty.setTaxCode(dto.taxCode());
        counterparty.setAddress(dto.address());
        counterparty.setPostalCode(CounterpartyMapper.blankToNull(dto.postalCode()));
        counterparty.setCity(CounterpartyMapper.blankToNull(dto.city()));
        counterparty.setProvince(CounterpartyMapper.upperOrNull(dto.province()));
        counterparty.setCountry(CounterpartyMapper.upperOrNull(dto.country()));
        counterparty.setContactName(dto.contactName());
        counterparty.setContactEmail(dto.contactEmail());
        counterparty.setContactPhone(dto.contactPhone());
        counterparty.setNotes(dto.notes());

        counterparty = counterpartiesRepository.save(counterparty);
        // Written now, so the answer carries the new version: an edit sent from
        // it must not be refused as made from an out-of-date copy.
        counterpartiesRepository.flush();
        return counterpartyMapper.toDTO(counterparty);
    }

    /**
     * Explicitly sets/replaces the IBAN this counterparty is trusted to be
     * paid at for SEPA payments -- a deliberate, separate action from the
     * general update endpoint, used after confirming a supplier's IBAN
     * change out of band. From then on, {@code SepaPaymentService} rejects
     * any invoice whose supplier IBAN doesn't match this one. Logs the old
     * and new IBAN (masked) so a change here is forensically traceable,
     * unlike the generic audit aspect which only records the method name.
     */
    @Transactional
    public CounterpartyDTO confirmVerifiedIban(UUID id, VerifyCounterpartyIbanRequest request) {
        Counterparty counterparty = findCounterpartyInScope(id)
                .orElseThrow(() -> new CounterpartyNotFoundException(COUNTERPARTY_ID_PREFIX + id + NOT_FOUND_SUFFIX));

        String normalizedIban = request.iban().replace(" ", "").toUpperCase(Locale.ROOT);
        if (!IbanValidator.isValid(normalizedIban)) {
            throw new IllegalArgumentException("IBAN non valido");
        }
        String normalizedBic = request.bic() != null
                ? request.bic().replace(" ", "").toUpperCase(Locale.ROOT)
                : null;

        String previousIban = counterparty.getVerifiedIban();
        counterparty.setVerifiedIban(normalizedIban);
        counterparty.setVerifiedBic(normalizedBic == null || normalizedBic.isBlank() ? null : normalizedBic);
        counterparty = counterpartiesRepository.save(counterparty);

        String username = AuthenticatedUserUtils.getUsernameOrThrow();
        String action = previousIban == null ? "set" : "changed";
        String details = "Verified IBAN for counterparty " + id + " " + action
                + " (" + IbanValidator.mask(previousIban) + " -> " + IbanValidator.mask(normalizedIban) + ")";
        auditLogService.save("VERIFIED_IBAN_CONFIRMED", "Counterparty", id, username, TenantContext.require(), details);

        return counterpartyMapper.toDTO(counterparty);
    }

    @Transactional
    public void deleteCounterparty(UUID id) {
        Counterparty counterparty = findCounterpartyInScope(id)
                .orElseThrow(() -> new CounterpartyNotFoundException(COUNTERPARTY_ID_PREFIX + id + NOT_FOUND_SUFFIX));
        counterpartiesRepository.delete(counterparty);
    }

    /**
     * Refuses a VAT number that another counterparty of the organization
     * already has ({@code self} excluded, for an update). The VAT number
     * identifies the company and supplier invoices are matched to it: two
     * cards with the same one would split its contracts and make the match
     * ambiguous. Spaces, case and the Italian "IT" prefix do not make a
     * different number. A blank VAT number is never a duplicate.
     */
    private void refuseDuplicateVatNumber(String vatNumber, UUID orgId, UUID self) {
        String key = vatKey(vatNumber);
        if (key == null) return;
        counterpartiesRepository.findAllByOrganizationId(orgId).stream()
                .filter(other -> !other.getId().equals(self))
                .filter(other -> key.equals(vatKey(other.getVatNumber())))
                .findFirst()
                .ifPresent(other -> {
                    throw new DuplicateCounterpartyException(
                            "Esiste già «" + other.getName() + "» con questa partita IVA.");
                });
    }

    /** The VAT number as compared: no spaces, upper case, "IT" dropped from an Italian one. */
    static String vatKey(String vatNumber) {
        String normalized = VatNumbers.normalize(vatNumber);
        if (normalized == null || normalized.isEmpty()) return null;
        return ITALIAN_WITH_PREFIX.matcher(normalized).matches() ? normalized.substring(2) : normalized;
    }

    /**
     * Finds a counterparty by exact (case-insensitive) name within the current
     * tenant, creating one with type {@link CounterpartyType#CUSTOMER} if none
     * exists. Used by {@code ContractImportService} so an Excel import doesn't
     * force the user to pre-create every counterparty by hand first.
     */
    @Transactional
    public Counterparty resolveOrCreateByName(String name) {
        UUID orgId = TenantContext.require();
        Optional<Counterparty> existing = counterpartiesRepository.findByNameIgnoreCaseAndOrganizationId(name, orgId);
        if (existing.isPresent()) {
            return existing.get();
        }

        Counterparty counterparty = Counterparty.builder()
                .name(name)
                .type(CounterpartyType.CUSTOMER)
                .build();
        Organization org = new Organization();
        org.setId(orgId);
        counterparty.setOrganization(org);
        return counterpartiesRepository.save(counterparty);
    }

    /** A supplier (or both): the only counterparties whose invoices reach BCM. */
    private static boolean isSupplier(Counterparty counterparty) {
        return counterparty.getType() == CounterpartyType.SUPPLIER || counterparty.getType() == CounterpartyType.BOTH;
    }
}
