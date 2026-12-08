/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.UUID;
import java.util.Optional;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.exception.ContractNotFoundException;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

/**
 * Shared tenant-scoping and manager-access guard for services that operate on
 * a {@link Contracts} by ID, such as document and invoice attachments.
 * Extracted from {@code ContractDocumentService} and
 * {@code ElectronicInvoiceService}, which were byte-for-byte identical here.
 */
@Component
public class ContractAccessGuard {

    private final ContractsRepository contractsRepository;
    private final UsersRepository usersRepository;

    public ContractAccessGuard(ContractsRepository contractsRepository, UsersRepository usersRepository) {
        this.contractsRepository = contractsRepository;
        this.usersRepository = usersRepository;
    }

    /**
     * Finds the contract by ID, scoped to the current tenant when
     * {@link TenantContext} carries an organization ID. Used to prevent
     * cross-tenant access to a contract's documents/invoices by ID.
     */
    public Contracts getContractInScope(UUID contractId) {
        UUID orgId = TenantContext.require();
        Optional<Contracts> contract = contractsRepository.findByIdAndOrganization_Id(contractId, orgId);
        return contract.orElseThrow(() -> new ContractNotFoundException("Contratto ID " + contractId + " non trovato"));
    }

    /**
     * Locks the contract (SELECT ... FOR UPDATE, this organization only) before
     * a file is written for it, until the transaction ends. Deleting the
     * contract takes the same lock before listing its files
     * (ContractService.deleteContract), so the two never overlap: a file
     * written first is on that list; a contract deleted first refuses the
     * upload here, before anything reaches the disk (Codex review 6).
     */
    public void lockForNewFile(UUID contractId) {
        UUID orgId = TenantContext.require();
        contractsRepository.findByIdForUpdate(contractId, orgId)
                .orElseThrow(() -> new ContractNotFoundException("Contratto ID " + contractId + " non trovato"));
    }

    /**
     * The contracts the caller may reach, as a scope: {@code null} for an admin
     * (the whole organization), the caller's manager id for a responsabile.
     * A responsabile without a manager profile gets a scope no contract has.
     */
    public UUID managerScope() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            throw new AccessDeniedException("non autenticato");
        }
        UUID orgId = TenantContext.require();
        Users user = usersRepository.findByUsernameAndOrganizationId(auth.getName(), orgId)
                .orElseThrow(() -> new AccessDeniedException("utente non trovato nell'organizzazione"));
        if (!"MANAGER".equals(user.getRole().getRole())) {
            return null;
        }
        return user.getManager() != null ? user.getManager().getId() : new UUID(0L, 0L);
    }

    /**
     * Throws {@link AccessDeniedException} when the caller is a MANAGER not
     * assigned to the given contract. Fails closed: no authenticated user, no
     * organization or no such user in it is refused too, never waved through.
     */
    public void checkManagerCanAccess(Contracts contract) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            throw new AccessDeniedException("non autenticato");
        }
        UUID orgId = TenantContext.require();
        Users user = usersRepository.findByUsernameAndOrganizationId(auth.getName(), orgId)
                .orElseThrow(() -> new AccessDeniedException("utente non trovato nell'organizzazione"));
        if (!"MANAGER".equals(user.getRole().getRole())) {
            return;
        }
        UUID managerId = user.getManager() != null ? user.getManager().getId() : null;
        UUID contractManagerId = contract.getManager() != null ? contract.getManager().getId() : null;
        if (managerId == null || !managerId.equals(contractManagerId)) {
            throw new AccessDeniedException("non autorizzato ad accedere al contratto: " + contract.getId());
        }
    }
}
