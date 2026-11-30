/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * An invitation sent but not accepted yet, for the admin to see and cancel.
 * Never the link or its token: only who, for which responsabile, until when.
 *
 * @param id the invitation's id, to cancel it
 * @param email the invited address (their future login)
 * @param managerName the responsabile profile the invitation is for
 * @param expiresAt when the link stops working by itself
 */
public record PendingInviteDTO(UUID id, String email, String managerName, LocalDateTime expiresAt) {}
