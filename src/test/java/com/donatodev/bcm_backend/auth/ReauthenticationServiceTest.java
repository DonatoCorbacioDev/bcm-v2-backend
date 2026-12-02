/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.jwt.JwtUtils;
import com.donatodev.bcm_backend.repository.UsersRepository;
import com.donatodev.bcm_backend.service.CurrentUserResolver;
import com.donatodev.bcm_backend.service.TwoFactorAuthService;

/**
 * The confirmation's own rules, around what ReauthenticationTest checks over
 * HTTP: a locked account, the 2FA code, the failure that locks the account,
 * and the success that starts the count again.
 */
class ReauthenticationServiceTest {

    private static final String PASSWORD = "not-a-real-password";

    private final CurrentUserResolver currentUser = mock(CurrentUserResolver.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final TwoFactorAuthService twoFactor = mock(TwoFactorAuthService.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final LoginAttemptMonitor attempts = mock(LoginAttemptMonitor.class);
    private final JwtUtils jwt = mock(JwtUtils.class);
    private final ReauthenticationService service =
            new ReauthenticationService(currentUser, encoder, twoFactor, users, attempts, jwt);

    private Users anna;

    @BeforeEach
    void signedIn() {
        anna = Users.builder().username("anna").passwordHash("test-hash").build();
        when(currentUser.resolve()).thenReturn(anna);
        when(encoder.matches(PASSWORD, "test-hash")).thenReturn(true);
        when(jwt.generateReauthToken(anna)).thenReturn("test-reauth-token");
    }

    @Test
    @DisplayName("a locked account is refused before the password is even checked")
    void lockedAccountIsRefused() {
        anna.setLockedUntil(LocalDateTime.now().plusMinutes(10));

        assertThatThrownBy(() -> service.confirm(PASSWORD, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LoginLockout.LOCKED_MESSAGE);
        verify(encoder, never()).matches(any(), any());
        verify(jwt, never()).generateReauthToken(any());
    }

    @Test
    @DisplayName("with 2FA on, the right password alone is not enough: the code is checked too")
    void twoFactorCodeIsChecked() {
        anna.setTotpEnabled(true);
        when(twoFactor.verifyCurrentCode(anna, "123456")).thenReturn(true);

        assertThat(service.confirm(PASSWORD, "123456")).isEqualTo("test-reauth-token");

        assertThatThrownBy(() -> service.confirm(PASSWORD, "000000"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ReauthenticationService.WRONG);
        verify(attempts).passwordFailed(anna);
    }

    @Test
    @DisplayName("the failure that reaches the limit locks the account and says so to the monitor")
    void lastFailureLocks() {
        anna.setFailedLoginAttempts(LoginLockout.MAX_FAILED_ATTEMPTS - 1);

        assertThatThrownBy(() -> service.confirm("wrong-password", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ReauthenticationService.WRONG);

        assertThat(anna.getLockedUntil()).isNotNull();
        verify(users).save(anna);
        verify(attempts).locked(anna);
    }

    @Test
    @DisplayName("a missing password is a failure like a wrong one")
    void missingPasswordFails() {
        assertThatThrownBy(() -> service.confirm(null, null)).hasMessage(ReauthenticationService.WRONG);
        verify(encoder, never()).matches(any(), anyString());
        assertThat(anna.getFailedLoginAttempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("a success after some failures starts the count again, and saves it")
    void successClearsTheCount() {
        anna.setFailedLoginAttempts(2);

        assertThat(service.confirm(PASSWORD, null)).isEqualTo("test-reauth-token");

        assertThat(anna.getFailedLoginAttempts()).isZero();
        verify(users).save(anna);
    }

    @Test
    @DisplayName("a success with nothing to clear writes nothing")
    void cleanSuccessSavesNothing() {
        assertThat(service.confirm(PASSWORD, null)).isEqualTo("test-reauth-token");
        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("outside a web request (a scheduled job) there is no confirmation to find: refused with a 428")
    void outsideARequestIsRefused() {
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();

        assertThatThrownBy(service::require)
                .isInstanceOf(com.donatodev.bcm_backend.exception.ReauthenticationRequiredException.class);
        verify(jwt).isReauthTokenFor(isNull(), any(), any());
    }
}
