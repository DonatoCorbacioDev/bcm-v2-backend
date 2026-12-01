/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.donatodev.bcm_backend.entity.ContractStatus;
import com.donatodev.bcm_backend.entity.Contracts;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.repository.ContractsRepository;
import com.donatodev.bcm_backend.repository.OrganizationRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

@Service
public class WeeklyDigestService {

    private static final Logger logger = LoggerFactory.getLogger(WeeklyDigestService.class);
    // The pieces every table of the email shares.
    private static final String TABLE_HEAD_START = "<table><thead><tr>";
    private static final String TABLE_BODY_START = "</tr></thead><tbody>";
    private static final String ROW_END = "</tr>";
    private static final String TABLE_END = "</tbody></table>";
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final int EXPIRY_WINDOW_DAYS = 30;
    private static final int MAX_ROWS = 5;
    private static final String CLOSE_DIV = "</div>";
    private static final String CLOSE_TD = "</td>";
    private static final Pattern CRLF_PATTERN = Pattern.compile("[\r\n]");

    private final OrganizationRepository organizationRepository;
    private final ContractsRepository contractsRepository;
    private final UsersRepository usersRepository;
    private final IEmailService emailService;

    public WeeklyDigestService(
            OrganizationRepository organizationRepository,
            ContractsRepository contractsRepository,
            UsersRepository usersRepository,
            IEmailService emailService) {
        this.organizationRepository = organizationRepository;
        this.contractsRepository = contractsRepository;
        this.usersRepository = usersRepository;
        this.emailService = emailService;
    }

    @Scheduled(cron = "0 0 8 * * MON")
    public void sendWeeklyDigests() {
        List<Organization> orgs = organizationRepository.findAll();
        logger.info("Weekly digest: processing {} organization(s)", orgs.size());
        int sent = 0;
        for (Organization org : orgs) {
            try {
                sent += sendDigestForOrg(org);
            } catch (Exception e) {
                String safeName = CRLF_PATTERN.matcher(org.getName()).replaceAll("_");
                logger.warn("Weekly digest failed for org {} (id={}): {}", safeName, org.getId(), e.getMessage());
            }
        }
        logger.info("Weekly digest complete: {} email(s) sent", sent);
    }

    int sendDigestForOrg(Organization org) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        LocalDate window = today.plusDays(EXPIRY_WINDOW_DAYS);

        // A tacit renewal's date is its last day to give notice, not its end
        // (the end only renews it): those go in their own list, first.
        List<Contracts> notice = contractsRepository.findByStatusAndOrganization_Id(ContractStatus.ACTIVE, org.getId())
                .stream()
                .filter(c -> c.noticeDeadline() != null
                        && !c.noticeDeadline().isBefore(today) && !c.noticeDeadline().isAfter(window))
                .sorted(Comparator.comparing(Contracts::noticeDeadline))
                .toList();
        List<Contracts> expiring = contractsRepository
                .findExpiringContractsByOrg(today, window, org.getId())
                .stream()
                .filter(c -> c.noticeDeadline() == null)
                .toList();
        if (expiring.isEmpty() && notice.isEmpty()) {
            return 0;
        }

        int count = 0;
        // The admins: the whole organization.
        String subject = buildSubject(notice.size(), expiring.size());
        String body = buildHtmlBody(org.getName(), today, expiring, notice, false);
        for (Users admin : usersRepository.findByOrganizationIdAndRoleRole(org.getId(), "ADMIN")) {
            String to = emailOf(admin);
            if (to != null) {
                emailService.sendEmail(to, subject, body);
                count++;
            }
        }
        // Each responsabile: only the contracts assigned to them, and nothing
        // when none of theirs is expiring. Monday morning they know their week
        // without opening BCM.
        for (Users manager : usersRepository.findByOrganizationIdAndRoleRole(org.getId(), "MANAGER")) {
            String to = emailOf(manager);
            if (to == null || manager.getManager().getId() == null) {
                continue;
            }
            UUID mine = manager.getManager().getId();
            List<Contracts> theirs = expiring.stream().filter(c -> assignedTo(c, mine)).toList();
            List<Contracts> theirNotice = notice.stream().filter(c -> assignedTo(c, mine)).toList();
            if (!theirs.isEmpty() || !theirNotice.isEmpty()) {
                emailService.sendEmail(to, buildSubject(theirNotice.size(), theirs.size()),
                        buildHtmlBody(org.getName(), today, theirs, theirNotice, true));
                count++;
            }
        }
        return count;
    }

    private static boolean assignedTo(Contracts contract, UUID managerId) {
        return contract.getManager() != null && managerId.equals(contract.getManager().getId());
    }

    /** The address of a user's manager profile, or null when there is none to write to. */
    private static String emailOf(Users user) {
        if (user.getManager() == null || user.getManager().getEmail() == null || user.getManager().getEmail().isBlank()) {
            return null;
        }
        return user.getManager().getEmail();
    }

    /** "1 disdetta da decidere, 2 contratti in scadenza": the notice deadlines first, they cost money. */
    private String buildSubject(int noticeCount, int expiringCount) {
        List<String> parts = new ArrayList<>();
        if (noticeCount > 0) {
            parts.add(noticeCount == 1 ? "1 disdetta da decidere" : noticeCount + " disdette da decidere");
        }
        if (expiringCount > 0) {
            parts.add(expiringCount == 1 ? "1 contratto in scadenza" : expiringCount + " contratti in scadenza");
        }
        return "[BCM] Riepilogo settimanale — " + String.join(", ", parts);
    }

    String buildHtmlBody(String orgName, LocalDate today, List<Contracts> expiring) {
        return buildHtmlBody(orgName, today, expiring, List.of(), false);
    }

    String buildHtmlBody(String orgName, LocalDate today, List<Contracts> expiring, boolean onlyTheirs) {
        return buildHtmlBody(orgName, today, expiring, List.of(), onlyTheirs);
    }

    /**
     * {@code notice}: tacit renewals whose last day to give notice is near;
     * {@code onlyTheirs}: the digest of a responsabile, about the contracts assigned to them.
     */
    String buildHtmlBody(String orgName, LocalDate today, List<Contracts> expiring, List<Contracts> notice,
            boolean onlyTheirs) {
        String generatedAt = LocalDateTime.now(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang='it'><head>")
          .append("<meta charset='UTF-8'>")
          .append("<style>")
          .append("body{font-family:Arial,sans-serif;color:#333;max-width:680px;margin:0 auto;padding:0}")
          .append(".header{background:#1e3a5f;color:#fff;padding:24px 32px}")
          .append(".header h1{margin:0;font-size:22px}")
          .append(".header p{margin:6px 0 0;font-size:13px;opacity:.8}")
          .append(".content{padding:24px 32px}")
          .append(".section-title{font-size:16px;font-weight:bold;color:#1e3a5f;border-bottom:2px solid #e8edf3;padding-bottom:8px;margin:24px 0 12px}")
          .append("table{width:100%;border-collapse:collapse;font-size:13px}")
          .append("th{background:#f0f4f8;color:#1e3a5f;text-align:left;padding:8px 10px;font-weight:600}")
          .append("td{padding:8px 10px;border-bottom:1px solid #e8edf3}")
          .append("tr:last-child td{border-bottom:none}")
          .append(".badge-urgent{background:#fee2e2;color:#991b1b;padding:2px 8px;border-radius:12px;font-size:11px;font-weight:600}")
          .append(".badge-warning{background:#fef3c7;color:#92400e;padding:2px 8px;border-radius:12px;font-size:11px;font-weight:600}")
          .append(".badge-normal{background:#dbeafe;color:#1e40af;padding:2px 8px;border-radius:12px;font-size:11px;font-weight:600}")
          .append(".empty{color:#6b7280;font-style:italic;font-size:13px;padding:12px 0}")
          .append(".footer{background:#f8fafc;padding:16px 32px;font-size:11px;color:#9ca3af;border-top:1px solid #e8edf3}")
          .append("</style></head><body>")
          .append("<div class='header'>")
          .append(onlyTheirs ? "<h1>I tuoi contratti questa settimana</h1>" : "<h1>Riepilogo settimanale BCM</h1>")
          .append("<p>").append(escapeHtml(orgName)).append(" &bull; ").append(today.format(DATE_FMT)).append("</p>")
          .append(CLOSE_DIV)
          .append("<div class='content'>");

        appendNoticeSection(sb, notice, today);
        appendExpiringSection(sb, expiring, today);
        appendCriticalSection(sb, expiring, today);

        sb.append(CLOSE_DIV)
          .append("<div class='footer'>")
          .append("Business Contracts Manager &bull; Generato il ").append(generatedAt)
          .append("<br>Questo messaggio è stato inviato automaticamente. Non rispondere a questa email.")
          .append(CLOSE_DIV)
          .append("</body></html>");

        return sb.toString();
    }

    private void appendExpiringSection(StringBuilder sb, List<Contracts> expiring, LocalDate today) {
        sb.append("<div class='section-title'>Contratti che finiscono (prossimi ").append(EXPIRY_WINDOW_DAYS).append(" giorni)</div>");
        if (expiring.isEmpty()) {
            sb.append("<p class='empty'>Nessun contratto in scadenza nei prossimi ").append(EXPIRY_WINDOW_DAYS).append(" giorni.</p>");
            return;
        }
        sb.append(TABLE_HEAD_START)
          .append("<th>Contratto</th><th>Controparte</th><th>Scadenza</th><th>Urgenza</th>")
          .append(TABLE_BODY_START);
        for (Contracts c : expiring.stream().limit(MAX_ROWS).toList()) {
            // Whole days: Period.getDays() would give 1 for "1 month and 1 day".
            long daysLeft = ChronoUnit.DAYS.between(today, c.getEndDate());
            sb.append("<tr>")
              .append("<td>").append(escapeHtml(c.getContractNumber())).append(CLOSE_TD)
              .append("<td>").append(escapeHtml(c.getCounterparty().getName())).append(CLOSE_TD)
              .append("<td>").append(c.getEndDate().format(DATE_FMT)).append(CLOSE_TD)
              .append("<td><span class='").append(urgencyBadge(daysLeft)).append("'>").append(urgencyLabel(daysLeft)).append("</span>").append(CLOSE_TD)
              .append(ROW_END);
        }
        sb.append(TABLE_END);
        if (expiring.size() > MAX_ROWS) {
            sb.append("<p style='font-size:12px;color:#6b7280;margin-top:8px'>")
              .append("+ ").append(expiring.size() - MAX_ROWS)
              .append(" altri contratti in scadenza. Accedi a BCM per la lista completa.</p>");
        }
    }

    private void appendNoticeSection(StringBuilder sb, List<Contracts> notice, LocalDate today) {
        if (notice.isEmpty()) {
            return;
        }
        sb.append("<div class='section-title'>Ultimo giorno per disdire (prossimi ").append(EXPIRY_WINDOW_DAYS).append(" giorni)</div>")
          .append("<p style='font-size:13px;color:#4b5563;margin:0 0 10px'>Se la disdetta non arriva entro quel giorno,"
                  + " il contratto si rinnova da solo.</p>")
          .append(TABLE_HEAD_START)
          .append("<th>Contratto</th><th>Controparte</th><th>Disdici entro</th><th>Mancano</th>")
          .append(TABLE_BODY_START);
        for (Contracts c : notice.stream().limit(MAX_ROWS).toList()) {
            long daysLeft = ChronoUnit.DAYS.between(today, c.noticeDeadline());
            String left;
            if (daysLeft == 0) {
                left = "oggi";
            } else if (daysLeft == 1) {
                left = "1 giorno";
            } else {
                left = daysLeft + " giorni";
            }
            sb.append("<tr>")
              .append("<td>").append(escapeHtml(c.getContractNumber())).append(CLOSE_TD)
              .append("<td>").append(escapeHtml(c.getCounterparty().getName())).append(CLOSE_TD)
              .append("<td style='font-weight:600'>").append(c.noticeDeadline().format(DATE_FMT)).append(CLOSE_TD)
              .append("<td><span class='").append(urgencyBadge(daysLeft)).append("'>").append(left).append("</span>").append(CLOSE_TD)
              .append(ROW_END);
        }
        sb.append(TABLE_END);
        if (notice.size() > MAX_ROWS) {
            sb.append("<p style='font-size:12px;color:#6b7280;margin-top:8px'>")
              .append("+ ").append(notice.size() - MAX_ROWS)
              .append(" altre disdette da decidere. Accedi a BCM per la lista completa.</p>");
        }
    }

    private void appendCriticalSection(StringBuilder sb, List<Contracts> expiring, LocalDate today) {
        List<Contracts> critical = expiring.stream()
                .filter(c -> c.getEndDate() != null && ChronoUnit.DAYS.between(today, c.getEndDate()) <= 7)
                .limit(MAX_ROWS)
                .toList();
        if (critical.isEmpty()) {
            return;
        }
        sb.append("<div class='section-title'>Contratti critici (&le;7 giorni alla scadenza)</div>")
          .append(TABLE_HEAD_START)
          .append("<th>Contratto</th><th>Controparte</th><th>Progetto</th><th>Scadenza</th>")
          .append(TABLE_BODY_START);
        for (Contracts c : critical) {
            String project = c.getProjectName() != null ? c.getProjectName() : "—";
            sb.append("<tr>")
              .append("<td>").append(escapeHtml(c.getContractNumber())).append(CLOSE_TD)
              .append("<td>").append(escapeHtml(c.getCounterparty().getName())).append(CLOSE_TD)
              .append("<td>").append(escapeHtml(project)).append(CLOSE_TD)
              .append("<td style='color:#991b1b;font-weight:600'>").append(c.getEndDate().format(DATE_FMT)).append(CLOSE_TD)
              .append(ROW_END);
        }
        sb.append(TABLE_END);
    }

    private static String urgencyBadge(long daysLeft) {
        if (daysLeft <= 7) return "badge-urgent";
        if (daysLeft <= 14) return "badge-warning";
        return "badge-normal";
    }

    private static String urgencyLabel(long daysLeft) {
        if (daysLeft <= 7) return "Critico";
        if (daysLeft <= 14) return "Urgente";
        return "In scadenza";
    }

    private static String escapeHtml(String s) {
        if (s == null) return "—";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
