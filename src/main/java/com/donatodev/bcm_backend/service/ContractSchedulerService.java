/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.time.LocalDate;
import java.time.Year;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import com.donatodev.bcm_backend.entity.ContractHistory;
import com.donatodev.bcm_backend.entity.ContractReminder;
import com.donatodev.bcm_backend.entity.ContractReminder.Kind;
import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.repository.ContractHistoryRepository;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

/**
 * Scheduled service for automatic contract status updates and email
 * notifications.
 */
@Service
public class ContractSchedulerService {

    private static final Logger logger = LoggerFactory.getLogger(ContractSchedulerService.class);
    private static final Pattern CRLF_PATTERN = Pattern.compile("[\r\n]");
    /** Days before the date that matters, smallest first. */
    private static final int[] NOTIFICATION_THRESHOLDS = {1, 7, 14, 30};
    /**
     * How late a missed threshold is still sent: a reminder due on a day the
     * server was down goes out up to 3 days later (the 1-day one until the
     * day itself), never after the next threshold has come.
     */
    static final int CATCH_UP_DAYS = 3;

    private final ContractsRepository contractsRepository;
    private final ContractHistoryRepository contractHistoryRepository;
    private final UsersRepository usersRepository;
    private final IEmailService emailService;
    private final AgentNotificationService agentNotificationService;
    private final ContractReminderLog reminderLog;

    public ContractSchedulerService(
            ContractsRepository contractsRepository,
            ContractHistoryRepository contractHistoryRepository,
            UsersRepository usersRepository,
            IEmailService emailService,
            AgentNotificationService agentNotificationService,
            ContractReminderLog reminderLog) {
        this.contractsRepository = contractsRepository;
        this.contractHistoryRepository = contractHistoryRepository;
        this.usersRepository = usersRepository;
        this.emailService = emailService;
        this.agentNotificationService = agentNotificationService;
        this.reminderLog = reminderLog;
    }

    /**
     * Automatically expires contracts that have passed their end date. Runs
     * every day at 1:00 AM.
     */
    @Scheduled(cron = "0 0 1 * * *")
    @Transactional
    public void expireOverdueContracts() {
        performExpirationCheck();
    }

    /**
     * Sends threshold-based reminders to managers, by email and in the app,
     * at 30, 14, 7 and 1 day(s) before the date that matters, each once per
     * channel (ContractReminderLog).
     * For a contract that renews tacitly with a stated notice period that date
     * is the last day to give notice (by its end date it would already be too
     * late), otherwise the end date. Runs every hour from 9 to 18: a failed
     * email or notification is tried again the next hour, and a reminder missed while the
     * server was down goes out late (CATCH_UP_DAYS) rather than never.
     */
    @Scheduled(cron = "0 0 9-18 * * *")
    @Transactional
    public void sendExpirationNotifications() {
        logger.info("Starting contract expiration notifications check...");

        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        int notificationsSent = 0;

        int furthest = NOTIFICATION_THRESHOLDS[NOTIFICATION_THRESHOLDS.length - 1];
        for (Contracts contract : contractsRepository.findByStatusAndEndDateBetween(
                ContractStatus.ACTIVE, today, today.plusDays(furthest))) {
            // Reminded about its notice deadline instead, below.
            if (contract.noticeDeadline() == null) {
                notificationsSent += remind(contract, Kind.EXPIRY, contract.getEndDate(), today);
            }
        }
        for (Contracts contract : contractsRepository.findByStatusAndAutoRenewTrueAndNoticeDaysIsNotNull(ContractStatus.ACTIVE)) {
            notificationsSent += remind(contract, Kind.NOTICE_DEADLINE, contract.noticeDeadline(), today);
        }

        logger.info("Expiration notifications completed. {} notifications sent.", notificationsSent);
    }

    /**
     * The threshold a date this many days away falls under, if a reminder is
     * due: on the threshold day itself or up to CATCH_UP_DAYS after it.
     */
    static OptionalInt dueThreshold(long daysLeft) {
        for (int threshold : NOTIFICATION_THRESHOLDS) {
            if (daysLeft <= threshold && daysLeft >= Math.max(0, threshold - CATCH_UP_DAYS)) {
                return OptionalInt.of(threshold);
            }
        }
        return OptionalInt.empty();
    }

    /**
     * Run contract expiration check once on application startup.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void runOnStartup() {
        logger.info("Running contract expiration check on application startup...");
        performExpirationCheck();
    }

    private int remind(Contracts contract, Kind kind, LocalDate date, LocalDate today) {
        int daysLeft = (int) ChronoUnit.DAYS.between(today, date);
        OptionalInt threshold = dueThreshold(daysLeft);
        if (threshold.isEmpty()) {
            return 0;
        }
        ContractReminderLog.Key key = new ContractReminderLog.Key(contract.getOrganization().getId(),
                contract.getId(), kind, date, threshold.getAsInt());
        Optional<ContractReminder> previous = reminderLog.find(key);
        boolean emailDone = previous.map(ContractReminderLog::emailDone).orElse(false);
        boolean appDone = previous.map(ContractReminderLog::appDone).orElse(false);
        if (emailDone && appDone) {
            return 0;
        }
        Managers manager = contract.getManager();
        String safeContractNumber = CRLF_PATTERN.matcher(contract.getContractNumber()).replaceAll("_");
        if (manager == null || manager.getEmail() == null) {
            logger.warn("Contract {} has no manager assigned or manager has no email", safeContractNumber);
            return 0;
        }
        if (previous.isPresent() && previous.get().getEmailStatus() == ContractReminder.EmailStatus.PENDING) {
            logger.warn("Reminder for contract {}: the last attempt's outcome is unknown, the email is sent again",
                    safeContractNumber);
        }
        // Recorded before anything goes out: what can't be recorded isn't sent.
        try {
            reminderLog.startAttempt(key, !emailDone);
        } catch (RuntimeException e) {
            logger.error("Reminder for contract {} not sent: it could not be recorded, will retry: {}",
                    safeContractNumber, e.getClass().getSimpleName(), e);
            return 0;
        }
        boolean emailSent = false;
        if (!emailDone) {
            emailSent = sendReminder(contract, manager, daysLeft, kind, safeContractNumber);
            recordEmail(key, emailSent, safeContractNumber);
        }
        if (!appDone) {
            notifyInApp(key, contract, kind, safeContractNumber);
        }
        return emailSent ? 1 : 0;
    }

    private void recordEmail(ContractReminderLog.Key key, boolean sent, String safeContractNumber) {
        try {
            reminderLog.finishEmail(key, sent);
        } catch (RuntimeException e) {
            // Stays PENDING: the next run sends it again.
            logger.error("Reminder for contract {}: the email's outcome could not be recorded, it will be sent again: {}",
                    safeContractNumber, e.getClass().getSimpleName(), e);
        }
    }

    private boolean sendReminder(Contracts contract, Managers manager, int daysLeft, Kind kind, String safeContractNumber) {
        try {
            sendReminderEmail(contract, manager, daysLeft, kind);
            String safeEmail = CRLF_PATTERN.matcher(manager.getEmail()).replaceAll("_");
            logger.info("{} notification sent for contract: {} ({}d) to manager: {}",
                    kind, safeContractNumber, daysLeft, safeEmail);
            return true;
        } catch (Exception e) {
            logger.error("Failed to send expiration notification for contract: {}, will retry", safeContractNumber, e);
            return false;
        }
    }

    private void notifyInApp(ContractReminderLog.Key key, Contracts contract, Kind kind, String safeContractNumber) {
        try {
            reminderLog.notifyInApp(key, () -> {
                if (kind == Kind.NOTICE_DEADLINE) {
                    agentNotificationService.notifyNoticeDeadline(contract);
                } else {
                    agentNotificationService.notifyExpiringContract(contract);
                }
            });
        } catch (RuntimeException e) {
            logger.error("Failed to create in-app notification for contract: {}, will retry", safeContractNumber, e);
        }
    }

    /**
     * Core logic for expiring overdue contracts.
     */
    private void performExpirationCheck() {
        logger.info("Starting automatic contract expiration check...");

        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        List<Contracts> overdueContracts = contractsRepository.findByStatusAndEndDateBefore(
                ContractStatus.ACTIVE, today);

        int expiredCount = 0;
        int renewedCount = 0;

        for (Contracts contract : overdueContracts) {
            String safeContractNumber = CRLF_PATTERN.matcher(contract.getContractNumber()).replaceAll("_");
            // Not given notice in time: it renewed, as the contract says.
            if (contract.renewsTacitly()) {
                renewTacitly(contract, today, safeContractNumber);
                renewedCount++;
            } else if (Boolean.TRUE.equals(contract.getAutoRenew())) {
                // Renews tacitly, but for how long isn't stated: marking it
                // EXPIRED would be false, extending it a guess. Left ACTIVE for
                // the user to update.
                logger.warn("Contract {} (ID: {}) renews tacitly but has no renewal length: left ACTIVE",
                        safeContractNumber, contract.getId());
            } else {
                logger.info("Expiring contract: {} (ID: {}) - End date: {}",
                        safeContractNumber,
                        contract.getId(),
                        contract.getEndDate());

                ContractStatus previousStatus = contract.getStatus();
                contract.setStatus(ContractStatus.EXPIRED);
                contractsRepository.save(contract);

                createHistoryRecord(contract, previousStatus);
                expiredCount++;
            }
        }

        logger.info("Contract expiration check completed. {} contracts expired, {} renewed tacitly.",
                expiredCount, renewedCount);
    }

    /**
     * Moves the end date forward by the renewal length, as many times as
     * needed to reach today (the job may not have run for a while). The
     * status stays ACTIVE, so no status-history row: the manager gets an
     * in-app notification instead. Financial values are not generated for
     * the new period here; the user does it from the contract.
     */
    private void renewTacitly(Contracts contract, LocalDate today, String safeContractNumber) {
        LocalDate previousEndDate = contract.getEndDate();
        LocalDate newEndDate = previousEndDate;
        while (newEndDate.isBefore(today)) {
            newEndDate = newEndDate.plusMonths(contract.getRenewalMonths());
        }
        contract.setEndDate(newEndDate);
        contractsRepository.save(contract);
        logger.info("Contract {} (ID: {}) renewed tacitly: end date {} -> {}",
                safeContractNumber, contract.getId(), previousEndDate, newEndDate);
        try {
            agentNotificationService.notifyTacitRenewal(contract, previousEndDate);
        } catch (Exception e) {
            logger.error("Failed to create in-app notification for renewed contract: {}", safeContractNumber, e);
        }
    }

    /** "si rinnova automaticamente per altri 12 mesi", in the singular for one month. */
    static String renewalPhrase(Integer months) {
        if (months == null) {
            return "si rinnova automaticamente";
        }
        return months == 1
                ? "si rinnova automaticamente per un altro mese"
                : "si rinnova automaticamente per altri " + months + " mesi";
    }

    /**
     * Sends a threshold-based reminder email to the manager, about the end
     * date or, for a contract renewing tacitly, the last day to give notice.
     *
     * @param daysLeft days remaining until that date: a threshold, or fewer when sent late
     */
    /** "restano 5 giorni per disdire il contratto X", "il contratto X scade domani"... */
    static String subjectLine(boolean notice, int daysLeft, String number) {
        if (notice) {
            return switch (daysLeft) {
                case 0 -> String.format("oggi è l'ultimo giorno per disdire il contratto %s", number);
                case 1 -> String.format("domani è l'ultimo giorno per disdire il contratto %s", number);
                default -> String.format("restano %d giorni per disdire il contratto %s", daysLeft, number);
            };
        }
        return switch (daysLeft) {
            case 0 -> String.format("il contratto %s scade oggi", number);
            case 1 -> String.format("il contratto %s scade domani", number);
            default -> String.format("il contratto %s scade tra %d giorni", number, daysLeft);
        };
    }

    /** "Restano <strong>5 giorni</strong>", "Oggi è <strong>l'ultimo giorno</strong>". */
    static String noticeBanner(int daysLeft) {
        return switch (daysLeft) {
            case 0 -> "Oggi è <strong>l'ultimo giorno</strong>";
            case 1 -> "Resta <strong>1 giorno</strong>";
            default -> "Restano <strong>" + daysLeft + " giorni</strong>";
        };
    }

    /** "tra <strong>5 giorni</strong>", "<strong>oggi</strong>". */
    static String expiryWhen(int daysLeft) {
        return switch (daysLeft) {
            case 0 -> "<strong>oggi</strong>";
            case 1 -> "tra <strong>1 giorno</strong>";
            default -> "tra <strong>" + daysLeft + " giorni</strong>";
        };
    }

    private void sendReminderEmail(Contracts contract, Managers manager, int daysLeft, Kind kind) {
        boolean notice = kind == Kind.NOTICE_DEADLINE;
        String number = contract.getContractNumber();
        String headerColor;
        String bannerBg;
        String bannerBorder;
        String urgencyText;
        String subjectPrefix;

        if (daysLeft <= 1) {
            subjectPrefix = "[BCM] Ultimo avviso — ";
            headerColor = "#dc2626";
            bannerBg = "#fee2e2";
            bannerBorder = "#dc2626";
            urgencyText = "Ultimo avviso";
        } else if (daysLeft <= 7) {
            subjectPrefix = "[BCM] Urgente — ";
            headerColor = "#ea580c";
            bannerBg = "#ffedd5";
            bannerBorder = "#ea580c";
            urgencyText = "Urgente";
        } else {
            subjectPrefix = "[BCM] Promemoria — ";
            headerColor = "#f59e0b";
            bannerBg = "#fef3c7";
            bannerBorder = "#f59e0b";
            urgencyText = "Promemoria";
        }

        String subject = subjectPrefix + subjectLine(notice, daysLeft, number);

        DateTimeFormatter italianDate = DateTimeFormatter.ofPattern("dd/MM/yyyy");
        String firstName = HtmlUtils.htmlEscape(manager.getFirstName());
        String lastName = HtmlUtils.htmlEscape(manager.getLastName());
        String contractNumber = HtmlUtils.htmlEscape(number);
        String customerName = HtmlUtils.htmlEscape(contract.getCounterparty().getName());
        String projectName = contract.getProjectName() != null
                ? HtmlUtils.htmlEscape(contract.getProjectName())
                : "";
        String expirationDate = contract.getEndDate().format(italianDate);

        String title;
        String bannerText;
        String dateRows;
        String closing;
        if (notice) {
            String renewal = renewalPhrase(contract.getRenewalMonths());
            title = "Termine di disdetta in arrivo";
            bannerText = noticeBanner(daysLeft) + " per disdire il contratto seguente: dopo, " + renewal + ".";
            dateRows = "<div class=\"detail\"><span class=\"label\">Ultimo giorno per disdire:</span>"
                    + " <span class=\"value\">" + contract.noticeDeadline().format(italianDate) + "</span></div>"
                    + "<div class=\"detail\"><span class=\"label\">Data di scadenza:</span>"
                    + " <span class=\"value\">" + expirationDate + "</span></div>"
                    + "<div class=\"detail\"><span class=\"label\">Preavviso:</span>"
                    + " <span class=\"value\">" + contract.getNoticeDays() + " giorni</span></div>";
            closing = "Decidi se rinnovarlo. Per disdirlo, verifica le modalità previste dal contratto "
                    + "e invia la disdetta entro il termine.";
        } else {
            title = "Contratto in scadenza";
            bannerText = "Il contratto seguente scade " + expiryWhen(daysLeft) + ".";
            dateRows = "<div class=\"detail\"><span class=\"label\">Data di scadenza:</span>"
                    + " <span class=\"value\">" + expirationDate + "</span></div>";
            closing = "Verifica il contratto e intervieni prima della data di scadenza.";
        }

        String body = "<!DOCTYPE html><html lang=\"it\"><head><style>"
                + "body { font-family: Arial, sans-serif; line-height: 1.6; color: #333; }"
                + ".container { max-width: 600px; margin: 0 auto; padding: 20px; }"
                + ".header { background-color: " + headerColor + "; color: white; padding: 20px; border-radius: 5px; }"
                + ".content { background-color: #f9fafb; padding: 20px; border-radius: 5px; margin-top: 20px; }"
                + ".detail { margin: 10px 0; }"
                + ".label { font-weight: bold; color: #555; }"
                + ".value { color: #111; }"
                + ".banner { background-color: " + bannerBg + "; border-left: 4px solid " + bannerBorder + "; padding: 10px; margin: 20px 0; }"
                + ".footer { margin-top: 20px; padding-top: 20px; border-top: 1px solid #ddd; font-size: 12px; color: #666; }"
                + "</style></head><body>"
                + "<div class=\"container\">"
                + "<div class=\"header\"><h2>" + title + "</h2></div>"
                + "<div class=\"content\">"
                + "<p>Gentile " + firstName + " " + lastName + ",</p>"
                + "<div class=\"banner\"><strong>" + urgencyText + " – azione richiesta</strong><br>"
                + bannerText + "</div>"
                + "<h3>Dettagli del contratto:</h3>"
                + "<div class=\"detail\"><span class=\"label\">Numero contratto:</span>"
                + " <span class=\"value\">" + contractNumber + "</span></div>"
                + "<div class=\"detail\"><span class=\"label\">Controparte:</span>"
                + " <span class=\"value\">" + customerName + "</span></div>"
                + "<div class=\"detail\"><span class=\"label\">Progetto:</span>"
                + " <span class=\"value\">" + projectName + "</span></div>"
                + dateRows
                + "<p style=\"margin-top: 20px;\">" + closing + "</p>"
                + "</div>"
                + "<div class=\"footer\">"
                + "<p>Notifica automatica di Business Contracts Manager.</p>"
                + "<p>&#169; " + Year.now(ZoneId.systemDefault()) + " BCM - Business Contracts Manager</p>"
                + "</div></div></body></html>";

        emailService.sendEmail(manager.getEmail(), subject, body);
    }

    /**
     * The change is made by the scheduler, so it is attributed to an ADMIN of
     * the contract's own organization - never to a user of another tenant. An
     * organization without an admin still gets the record, with no author
     * (shown as the system, as for a deleted user since V34).
     */
    private void createHistoryRecord(Contracts contract, ContractStatus previousStatus) {
        ContractHistory history = new ContractHistory();
        history.setContract(contract);
        history.setModifiedBy(adminOf(contract));
        history.setModificationDate(LocalDateTime.now(ZoneId.systemDefault()));
        history.setPreviousStatus(previousStatus);
        history.setNewStatus(ContractStatus.EXPIRED);

        contractHistoryRepository.save(history);
    }

    private Users adminOf(Contracts contract) {
        if (contract.getOrganization() == null) {
            return null;
        }
        return usersRepository.findByOrganizationIdAndRoleRole(contract.getOrganization().getId(), "ADMIN")
                .stream()
                .min(Comparator.comparing(Users::getId))
                .orElse(null);
    }
}
