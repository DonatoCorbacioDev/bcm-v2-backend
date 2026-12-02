/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuthenticatedUserTest {

    @Test
    @DisplayName("the same account is the same principal whatever else it carries; another username is another")
    void identityIsTheUsername() {
        AuthenticatedUser anna = new AuthenticatedUser(uid(1), "anna", "pw", List.of(() -> "ROLE_ADMIN"), 1L);
        AuthenticatedUser annaAgain = new AuthenticatedUser(uid(2), "anna", "other", List.of(), null);
        AuthenticatedUser luca = new AuthenticatedUser(uid(1), "luca", "pw", List.of(), 1L);

        assertThat(anna).isEqualTo(annaAgain).hasSameHashCodeAs(annaAgain).isNotEqualTo(luca);
    }
}
