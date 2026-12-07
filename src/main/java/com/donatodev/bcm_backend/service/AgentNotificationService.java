/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.UUID;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.NotificationType;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.repository.UsersRepository;

@Service
public class AgentNotificationService {

    private static final Logger logger = LoggerFactory.getLogger(AgentNotificationService.class);
    private static final String CRLF_REGEX = "[\r\n]";
    private static final String CONTRACT_PREFIX = "Contratto ";

    private final NotificationService notificationService;
    private final UsersRepository usersRepository;

    public AgentNotificationService(NotificationService notificationService, UsersRepository usersRepository) {
        this.notificationService = notificationService;
        this.usersRepository = usersRepository;
    }

    /**
     * The user account of the person who follows the contract, if there is
     * one: who the contract notifications go to. Found through the account's
     * own link to that manager, never through the email, which is unique only
     * within an organization: the same accountant may follow two companies,
     * and one company's contracts must not reach the other's account.
     */
    private Optional<Users> managerUser(Contracts contract) {
        Managers manager = contract.getManager();
        if (manager == null || contract.getOrganization() == null) {
            return Optional.empty();
        }
        UUID orgId = contract.getOrganization().getId();
        return usersRepository.findByManagerId(manager.getId())
                .filter(user -> user.getOrganization() != null && orgId.equals(user.getOrganization().getId()));
    }

    public void notifyExpiringContract(Contracts contract) {
        managerUser(contract).ifPresent(user -> {
            long daysLeft = ChronoUnit.DAYS.between(LocalDate.now(ZoneId.systemDefault()), contract.getEndDate());
            String when = switch ((int) daysLeft) {
                case 0 -> "oggi";
                case 1 -> "tra 1 giorno";
                default -> "tra " + daysLeft + " giorni";
            };
            notificationService.createForUser(
                    user.getId(),
                    user.getOrganization().getId(),
                    "Contratto in scadenza",
                    CONTRACT_PREFIX + contract.getContractNumber() + " scade " + when
                            + " (" + contract.getCounterparty().getName() + ")",
                    NotificationType.WARNING
            );
        });
    }

    /** The last day to give notice of a tacitly renewing contract is near. */
    public void notifyNoticeDeadline(Contracts contract) {
        if (contract.noticeDeadline() == null) return;

        managerUser(contract).ifPresent(user -> {
            long daysLeft = ChronoUnit.DAYS.between(LocalDate.now(ZoneId.systemDefault()), contract.noticeDeadline());
            String left = switch ((int) daysLeft) {
                case 0 -> "Oggi è l'ultimo giorno";
                case 1 -> "Resta 1 giorno";
                default -> "Restano " + daysLeft + " giorni";
            };
            notificationService.createForUser(
                    user.getId(),
                    user.getOrganization().getId(),
                    "Termine di disdetta in arrivo",
                    left + " per disdire il contratto " + contract.getContractNumber()
                            + " (" + contract.getCounterparty().getName() + "), poi si rinnova automaticamente",
                    NotificationType.WARNING
            );
        });
    }

    /** A contract was not given notice in time and renewed tacitly. */
    public void notifyTacitRenewal(Contracts contract, LocalDate previousEndDate) {
        managerUser(contract).ifPresent(user -> {
            DateTimeFormatter italianDate = DateTimeFormatter.ofPattern("dd/MM/yyyy");
            notificationService.createForUser(
                    user.getId(),
                    user.getOrganization().getId(),
                    "Contratto rinnovato tacitamente",
                    CONTRACT_PREFIX + contract.getContractNumber() + " (" + contract.getCounterparty().getName()
                            + ") si è rinnovato: scadenza spostata dal " + previousEndDate.format(italianDate)
                            + " al " + contract.getEndDate().format(italianDate),
                    NotificationType.INFO
            );
        });
    }

    public void notifyHighRisk(Contracts contract, double riskScore) {
        managerUser(contract).ifPresent(user -> {
            String safeNumber = contract.getContractNumber().replaceAll(CRLF_REGEX, "_");
            logger.info("Creating high-risk notification for contract: {} (score: {})", safeNumber, riskScore);
            notificationService.createForUser(
                    user.getId(),
                    user.getOrganization().getId(),
                    "Contratto ad alto rischio rilevato",
                    CONTRACT_PREFIX + contract.getContractNumber() + " ha un punteggio di rischio del "
                            + String.format("%.0f%%", riskScore * 100),
                    NotificationType.ERROR
            );
        });
    }

    public void notifyAnomalyDetected(Contracts contract, String anomalyMessage) {
        managerUser(contract).ifPresent(user -> {
            notificationService.createForUser(
                    user.getId(),
                    user.getOrganization().getId(),
                    "Anomalia rilevata",
                    CONTRACT_PREFIX + contract.getContractNumber() + ": " + anomalyMessage,
                    NotificationType.WARNING
            );
        });
    }

    /**
     * Notifies every user in the contract's organization who can approve
     * contracts (ADMINs, plus anyone with the approval permission) that a
     * contract has been submitted for review.
     */
    public void notifySubmittedForReview(Contracts contract) {
        if (contract.getOrganization() == null) return;
        UUID orgId = contract.getOrganization().getId();

        for (Users approver : approversForOrg(orgId)) {
            notificationService.createForUser(
                    approver.getId(),
                    orgId,
                    "Contratto in attesa di revisione",
                    CONTRACT_PREFIX + contract.getContractNumber() + " (" + contract.getCounterparty().getName()
                            + ") è stato inviato per la revisione",
                    NotificationType.INFO
            );
        }
    }

    /**
     * Notifies the contract's manager that it was approved and is now active.
     */
    public void notifyWorkflowApproved(Contracts contract) {
        notifySubmitter(contract, "Contratto approvato",
                CONTRACT_PREFIX + contract.getContractNumber() + " è stato approvato ed è ora attivo",
                NotificationType.INFO);
    }

    /**
     * Notifies the contract's manager that it was rejected, with the
     * reviewer's comment.
     */
    public void notifyWorkflowRejected(Contracts contract, String comment) {
        notifySubmitter(contract, "Contratto respinto",
                CONTRACT_PREFIX + contract.getContractNumber() + " è stato riportato in bozza: " + comment,
                NotificationType.WARNING);
    }

    private void notifySubmitter(Contracts contract, String title, String message, NotificationType type) {
        managerUser(contract).ifPresent(user -> {
            notificationService.createForUser(user.getId(), user.getOrganization().getId(), title, message, type);
        });
    }

    private List<Users> approversForOrg(UUID orgId) {
        Map<UUID, Users> byId = new LinkedHashMap<>();
        for (Users u : usersRepository.findByOrganizationIdAndRoleRole(orgId, "ADMIN")) {
            byId.put(u.getId(), u);
        }
        for (Users u : usersRepository.findByOrganizationIdAndCanApproveContractsTrue(orgId)) {
            byId.put(u.getId(), u);
        }
        return List.copyOf(byId.values());
    }
}
