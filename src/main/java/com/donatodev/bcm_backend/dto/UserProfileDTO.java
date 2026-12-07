/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto;

import java.util.UUID;

/**
 * DTO used for returning public profile information of a user.
 * <p>
 * This is typically used in GET endpoints to expose only safe and relevant
 * information about the currently authenticated user.
 *
 * @param id       the unique identifier of the user
 * @param username the username of the user
 * @param role     the role assigned to the user (e.g., ADMIN, MANAGER)
 * @param verified true if the user's email has been verified
 * @param canApproveContracts whether the user can approve/reject contracts submitted for review
 * @param organizationName the name of the organization the user belongs to
 */
public record UserProfileDTO(
    UUID id,
    String username,
    String role,
    boolean verified,
    boolean canApproveContracts,
    String organizationName,
    // The person's first name, from their manager profile (null without one):
    // what the app greets them with, instead of the username.
    String firstName,
    // The last name too: a cancellation letter is signed with both.
    String lastName,
    // True for the public demo login: the profile page shows password and
    // two-factor as disabled instead of forms the backend would refuse.
    boolean demoAccount
) {}
