/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.time.LocalDate;

/**
 * Interface defining email service operations.
 * <p>
 * Provides methods to send the transactional emails BCM needs (password reset,
 * registration code, invitations, notifications).
 */
public interface IEmailService {

    /**
     * Sends a password reset email.
     *
     * @param to the recipient's email address
     * @param resetLink the password reset link to be included in the email
     * @param username the account the link resets: one address may hold
     *        accounts in several organizations, each with its own link
     * @param organizationName the organization of that account
     */
    void sendResetPasswordEmail(String to, String resetLink, String username, String organizationName);

    /**
     * Sends a manager invitation: the link where the invited person chooses
     * a password and joins the organization. The link is a credential.
     *
     * @param to the invited person's email address (also their username)
     * @param inviteLink the one-time link to complete the invitation
     * @param organizationName the organization they are invited into
     * @param invitedBy the username of the admin who sent the invitation
     * @param validityHours how long the link works
     */
    void sendInviteEmail(String to, String inviteLink, String organizationName, String invitedBy, int validityHours);

    /**
     * Sends the one-time code that confirms a self-service registration and
     * signs the specific approval of the Terms' onerous clauses.
     *
     * @param to               the future administrator's email address
     * @param code             the 6-digit code to type back
     * @param validityMinutes  how long the code stays valid
     */
    void sendRegistrationCode(String to, String code, int validityMinutes);

    /**
     * Sends the one-time code that confirms an organization deletion request.
     *
     * @param to               the requesting admin's email address
     * @param organizationName the organization that would be deleted
     * @param code             the 6-digit code to type back
     * @param validityMinutes  how long the code stays valid
     */
    void sendOrganizationDeletionCode(String to, String organizationName, String code, int validityMinutes);

    /**
     * Tells an admin that the organization's deletion is scheduled, and until
     * when it can still be cancelled and the data exported.
     *
     * @param to               an admin's email address
     * @param organizationName the organization being deleted
     * @param requestedBy      username of the admin who confirmed it
     * @param scheduledFor     the day the data will be deleted
     */
    void sendOrganizationDeletionScheduled(String to, String organizationName, String requestedBy,
            LocalDate scheduledFor);

    /**
     * Tells an admin that a scheduled deletion was cancelled.
     *
     * @param to               an admin's email address
     * @param organizationName the organization that stays
     * @param cancelledBy      username of the admin who cancelled it
     */
    void sendOrganizationDeletionCancelled(String to, String organizationName, String cancelledBy);

    /**
     * Tells a former admin that the organization and its data are now deleted.
     *
     * @param to               the address the admin had, read before the deletion
     * @param organizationName the organization that was deleted
     */
    void sendOrganizationDeleted(String to, String organizationName);

    /**
     * Sends a generic email with custom subject and body.
     *
     * @param to the recipient's email address
     * @param subject the email subject
     * @param body the email body (can be HTML)
     */
    void sendEmail(String to, String subject, String body);
}
