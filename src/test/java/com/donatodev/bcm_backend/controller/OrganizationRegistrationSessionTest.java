/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.donatodev.bcm_backend.auth.AuthResponseDTO;
import com.donatodev.bcm_backend.auth.LoginOutcome;
import com.donatodev.bcm_backend.auth.RefreshCookieFactory;
import com.donatodev.bcm_backend.service.OrganizationRegistrationService;

/**
 * The registration's last step when it opens a session at once: an
 * administrator exempt from 2FA (the demo's internal one). The access token in
 * the body, the refresh token only in its HttpOnly cookie.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrganizationRegistrationSessionTest {

    @Autowired private MockMvc mockMvc;
    @MockitoBean private OrganizationRegistrationService registrationService;

    @Test
    @DisplayName("a confirmed registration with a session: 201, the access token, the refresh token only in the cookie")
    void opensTheSession() throws Exception {
        when(registrationService.confirm(eq("test-registration"), eq("123456"), any()))
                .thenReturn(new LoginOutcome(new AuthResponseDTO("test-access-token", "test-refresh-token"), null));

        mockMvc.perform(post("/organizations/register/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"registrationId\":\"test-registration\",\"code\":\"123456\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").value("test-access-token"))
                .andExpect(jsonPath("$.mfaSetupRequired").value(false))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(cookie().value(RefreshCookieFactory.COOKIE_NAME, "test-refresh-token"))
                .andExpect(cookie().httpOnly(RefreshCookieFactory.COOKIE_NAME, true));
    }
}
