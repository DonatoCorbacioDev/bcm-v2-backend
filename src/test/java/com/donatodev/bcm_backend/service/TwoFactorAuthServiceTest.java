package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.donatodev.bcm_backend.auth.AuthResponseDTO;
import com.donatodev.bcm_backend.auth.LoginLockout;
import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.TotpConfirmResponse;
import com.donatodev.bcm_backend.dto.TotpSetupResponse;
import com.donatodev.bcm_backend.entity.TotpRecoveryCode;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.exception.UserNotFoundException;
import com.donatodev.bcm_backend.jwt.JwtUtils;
import com.donatodev.bcm_backend.repository.TotpRecoveryCodeRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;
import com.donatodev.bcm_backend.util.TotpUtil;

@ExtendWith(MockitoExtension.class)
class TwoFactorAuthServiceTest {

    /** The organization every request carries (its token's); a test that needs another sets its own. */
    private static final UUID TENANT = uid(1);

    @BeforeEach
    void setup() {
        TenantContext.set(TENANT);
        twoFactorAuthService = new TwoFactorAuthService(
                usersRepository, recoveryCodeRepository, totpEncryptionService,
                passwordEncoder, jwtUtils, refreshTokenService, new CurrentUserResolver(usersRepository),
                sessionRevocationService, loginAttemptMonitor, auditLogService);
        // pass-through "encryption" so plaintext secrets can be asserted on directly
        lenient().when(totpEncryptionService.encrypt(anyString())).thenAnswer(inv -> "ENC(" + inv.getArgument(0) + ")");
        lenient().when(totpEncryptionService.decrypt(anyString())).thenAnswer(inv -> {
            String value = inv.getArgument(0);
            return value.substring(4, value.length() - 1);
        });
    }

    @AfterEach
    void leaveTenant() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private static final String USERNAME = "admin";
    private static final UUID ORG_ID = uid(5);

    @Mock private UsersRepository usersRepository;
    @Mock private TotpRecoveryCodeRepository recoveryCodeRepository;
    @Mock private TotpEncryptionService totpEncryptionService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtUtils jwtUtils;
    @Mock private RefreshTokenService refreshTokenService;
    @Mock private SessionRevocationService sessionRevocationService;
    @Mock private com.donatodev.bcm_backend.auth.LoginAttemptMonitor loginAttemptMonitor;
    @Mock private AuditLogService auditLogService;

    private TwoFactorAuthService twoFactorAuthService;

    private void authenticateAs(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, null, List.of()));
    }

    private String codeAt(String secret, long timeStep) throws Exception {
        Method m = TotpUtil.class.getDeclaredMethod("generateCode", String.class, long.class);
        m.setAccessible(true);
        return (String) m.invoke(null, secret, timeStep);
    }

    private String currentCode(String secret) throws Exception {
        return codeAt(secret, Instant.now().getEpochSecond() / 30);
    }

    @Nested
    @DisplayName("setup")
    class Setup {

        @Test
        @DisplayName("generates and stores a new secret with 2FA not yet enabled")
        void shouldGenerateAndStoreSecret() {
            authenticateAs(USERNAME);
            Users user = Users.builder().username(USERNAME).build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            TotpSetupResponse response = twoFactorAuthService.setup();

            assertNotNull(response.secret());
            assertTrue(response.otpAuthUri().contains("BCM:admin"));
            assertFalse(user.isTotpEnabled());
            assertEquals("ENC(" + response.secret() + ")", user.getTotpSecretEncrypted());
            verify(usersRepository).save(user);
        }

        @Test
        @DisplayName("is refused while 2FA is on: a session alone can't drop it by replacing the secret")
        void shouldNotReplaceAnActiveSecret() {
            authenticateAs(USERNAME);
            Users user = Users.builder().username(USERNAME).totpEnabled(true).totpSecretEncrypted("ENC(OLD)").build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            assertThrows(IllegalArgumentException.class, () -> twoFactorAuthService.setup());

            assertTrue(user.isTotpEnabled());
            assertEquals("ENC(OLD)", user.getTotpSecretEncrypted());
            verify(usersRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("enrollment with a setup token")
    class Enrollment {

        private Users pendingAdmin() {
            Users user = Users.builder().id(uid(9)).username(USERNAME).build();
            when(jwtUtils.isMfaSetupToken("setup-token")).thenReturn(true);
            when(jwtUtils.getOrganizationIdFromToken("setup-token")).thenReturn(ORG_ID);
            when(jwtUtils.getUsernameFromToken("setup-token")).thenReturn(USERNAME);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.of(user));
            return user;
        }

        @Test
        @DisplayName("setup then confirm turns 2FA on and only then opens the session")
        void shouldEnrollAndOpenTheSession() throws Exception {
            Users user = pendingAdmin();
            when(jwtUtils.generateToken(user)).thenReturn("access");
            when(refreshTokenService.createRefreshToken(user)).thenReturn("refresh");

            String secret = twoFactorAuthService.enrollSetup("setup-token").secret();
            TwoFactorAuthService.EnrollmentResult result =
                    twoFactorAuthService.enrollConfirm("setup-token", currentCode(secret));

            assertTrue(user.isTotpEnabled());
            assertEquals(10, result.recoveryCodes().size());
            assertEquals("access", result.session().token());
            verify(sessionRevocationService).credentialsChanged(user);
        }

        @Test
        @DisplayName("a wrong code turns nothing on and opens no session")
        void shouldRefuseAWrongCode() {
            Users user = pendingAdmin();
            twoFactorAuthService.enrollSetup("setup-token");

            assertThrows(IllegalArgumentException.class,
                    () -> twoFactorAuthService.enrollConfirm("setup-token", "000000"));

            assertFalse(user.isTotpEnabled());
            verify(refreshTokenService, never()).createRefreshToken(any());
        }

        @Test
        @DisplayName("anything but a setup token is refused, an MFA-pending one included")
        void shouldRefuseOtherTokens() {
            when(jwtUtils.isMfaSetupToken("mfa-pending")).thenReturn(false);

            assertThrows(BadCredentialsException.class, () -> twoFactorAuthService.enrollSetup("mfa-pending"));
            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.enrollConfirm("mfa-pending", "123456"));
            verify(usersRepository, never()).findByUsernameAndOrganizationId(anyString(), any());
        }

        @Test
        @DisplayName("a setup token can't stand in for the code at the second login step")
        void setupTokenIsNotAnMfaToken() {
            lenient().when(jwtUtils.isMfaPendingToken("setup-token")).thenReturn(true);
            when(jwtUtils.isMfaSetupToken("setup-token")).thenReturn(true);
            // Everything else about it is valid: only the setup claim must stop it.
            lenient().when(jwtUtils.getOrganizationIdFromToken("setup-token")).thenReturn(ORG_ID);
            lenient().when(jwtUtils.getUsernameFromToken("setup-token")).thenReturn(USERNAME);

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("setup-token", "123456"));
            verify(usersRepository, never()).findByUsernameAndOrganizationId(anyString(), any());
        }
    }

    @Nested
    @DisplayName("confirm")
    class Confirm {

        @Test
        @DisplayName("valid code enables 2FA and returns 10 recovery codes")
        void shouldConfirmWithValidCode() throws Exception {
            authenticateAs(USERNAME);
            String secret = TotpUtil.generateSecret();
            Users user = Users.builder().id(uid(1)).username(USERNAME)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));
            when(passwordEncoder.encode(anyString())).thenReturn("hashed");

            TotpConfirmResponse response = twoFactorAuthService.confirm(currentCode(secret));

            assertEquals(10, response.recoveryCodes().size());
            assertEquals(10, response.recoveryCodes().stream().distinct().count());
            assertTrue(user.isTotpEnabled());
            verify(recoveryCodeRepository).deleteByUserId(uid(1));
            // Sessions opened without 2FA end.
            verify(sessionRevocationService).credentialsChanged(user);
            verify(auditLogService).saveAboutUser("TOTP_ENABLED", user, null);

            ArgumentCaptor<List<TotpRecoveryCode>> captor = ArgumentCaptor.forClass(List.class);
            verify(recoveryCodeRepository).saveAll(captor.capture());
            assertEquals(10, captor.getValue().size());
        }

        @Test
        @DisplayName("wrong code throws and leaves 2FA disabled")
        void shouldRejectWrongCode() {
            authenticateAs(USERNAME);
            String secret = TotpUtil.generateSecret();
            Users user = Users.builder().id(uid(1)).username(USERNAME)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            assertThrows(IllegalArgumentException.class, () -> twoFactorAuthService.confirm("000000"));
            assertFalse(user.isTotpEnabled());
            verify(recoveryCodeRepository, never()).saveAll(any());
        }

        @Test
        @DisplayName("throws if setup was never called")
        void shouldRequireSetupFirst() {
            authenticateAs(USERNAME);
            Users user = Users.builder().id(uid(1)).username(USERNAME).build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            assertThrows(IllegalArgumentException.class, () -> twoFactorAuthService.confirm("123456"));
        }
    }

    @Nested
    @DisplayName("disable")
    class Disable {

        // The second factor is proved by ReauthenticationService before this is
        // called (TwoFactorAuthController, ReauthenticationServiceTest).
        @Test
        @DisplayName("disables 2FA, clears the secret and recovery codes, ends the other sessions")
        void shouldDisable() {
            authenticateAs(USERNAME);
            String secret = TotpUtil.generateSecret();
            Users user = Users.builder().id(uid(1)).username(USERNAME).totpEnabled(true)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            twoFactorAuthService.disable();

            assertFalse(user.isTotpEnabled());
            assertNull(user.getTotpSecretEncrypted());
            verify(recoveryCodeRepository).deleteByUserId(uid(1));
            verify(sessionRevocationService).credentialsChanged(user);
            verify(auditLogService).saveAboutUser("TOTP_DISABLED", user, null);
        }

        @Test
        @DisplayName("throws when 2FA isn't enabled")
        void shouldThrowWhenNotEnabled() {
            authenticateAs(USERNAME);
            Users user = Users.builder().id(uid(1)).username(USERNAME).totpEnabled(false).build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            assertThrows(IllegalArgumentException.class, () -> twoFactorAuthService.disable());
        }

        @Test
        @DisplayName("throws when 2FA is enabled but no secret was ever stored")
        void shouldThrowWhenEnabledWithoutSecret() {
            authenticateAs(USERNAME);
            Users user = Users.builder().id(uid(1)).username(USERNAME).totpEnabled(true).build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            assertThrows(IllegalArgumentException.class, () -> twoFactorAuthService.disable());
        }
    }

    @Nested
    @DisplayName("status")
    class Status {

        @Test
        @DisplayName("reflects the user's current enabled flag")
        void shouldReturnEnabledFlag() {
            authenticateAs(USERNAME);
            Users user = Users.builder().username(USERNAME).totpEnabled(true).build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            assertTrue(twoFactorAuthService.status().enabled());
        }
    }

    @Nested
    @DisplayName("verifyLogin")
    class VerifyLogin {

        @Test
        @DisplayName("valid MFA token + valid TOTP code issues real tokens")
        void shouldVerifyAndIssueTokens() throws Exception {
            String secret = TotpUtil.generateSecret();
            Users user = Users.builder().username(USERNAME).totpEnabled(true)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();

            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(ORG_ID);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.of(user));
            when(jwtUtils.generateToken(user)).thenReturn("real-access-token");
            when(refreshTokenService.createRefreshToken(user)).thenReturn("real-refresh-token");

            AuthResponseDTO response = twoFactorAuthService.verifyLogin("pending-token", currentCode(secret));

            assertEquals("real-access-token", response.token());
            assertEquals("real-refresh-token", response.refreshToken());
        }

        @Test
        @DisplayName("a valid unused recovery code also completes the login and gets marked used")
        void shouldVerifyWithRecoveryCode() {
            String secret = TotpUtil.generateSecret();
            Users user = Users.builder().id(uid(1)).username(USERNAME).totpEnabled(true)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();

            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(ORG_ID);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.of(user));

            TotpRecoveryCode recoveryCode = TotpRecoveryCode.builder().id(uid(9)).user(user).codeHash("hash").build();
            when(recoveryCodeRepository.findByUserIdAndUsedAtIsNull(uid(1))).thenReturn(List.of(recoveryCode));
            when(passwordEncoder.matches("ABCD-1234", "hash")).thenReturn(true);
            when(jwtUtils.generateToken(user)).thenReturn("real-access-token");
            when(refreshTokenService.createRefreshToken(user)).thenReturn("real-refresh-token");

            AuthResponseDTO response = twoFactorAuthService.verifyLogin("pending-token", "ABCD-1234");

            assertEquals("real-access-token", response.token());
            assertNotNull(recoveryCode.getUsedAt());
        }

        @Test
        @DisplayName("rejects a token that isn't MFA-pending")
        void shouldRejectNonPendingToken() {
            when(jwtUtils.isMfaPendingToken("not-pending")).thenReturn(false);

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("not-pending", "123456"));
        }

        @Test
        @DisplayName("rejects when the resolved user no longer has 2FA enabled")
        void shouldRejectWhenTotpNoLongerEnabled() {
            Users user = Users.builder().username(USERNAME).totpEnabled(false).build();

            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(ORG_ID);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.of(user));

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("pending-token", "123456"));
        }

        @Test
        @DisplayName("rejects a wrong code")
        void shouldRejectWrongCode() {
            String secret = TotpUtil.generateSecret();
            Users user = Users.builder().id(uid(1)).username(USERNAME).totpEnabled(true)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();

            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(ORG_ID);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.of(user));
            when(recoveryCodeRepository.findByUserIdAndUsedAtIsNull(uid(1))).thenReturn(List.of());

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("pending-token", "000000"));
        }

        /** A user with 2FA on, reached through a valid MFA-pending token. */
        private Users pendingLoginFor(String secret) {
            Users user = Users.builder().id(uid(1)).username(USERNAME).totpEnabled(true)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();
            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(ORG_ID);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.of(user));
            return user;
        }

        @Test
        @DisplayName("a wrong code counts against the login lock, and the fifth one locks the account")
        void wrongCodeCountsAgainstTheLock() {
            Users user = pendingLoginFor(TotpUtil.generateSecret());
            user.setFailedLoginAttempts(LoginLockout.MAX_FAILED_ATTEMPTS - 1);
            when(recoveryCodeRepository.findByUserIdAndUsedAtIsNull(uid(1))).thenReturn(List.of());

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("pending-token", "000000"));

            assertEquals(LoginLockout.MAX_FAILED_ATTEMPTS, user.getFailedLoginAttempts());
            assertNotNull(user.getLockedUntil());
            verify(usersRepository).save(user);
            // Recorded, and the owner told of the lock.
            verify(loginAttemptMonitor).codeFailed(user);
            verify(loginAttemptMonitor).locked(user);
        }

        @Test
        @DisplayName("a locked account is refused before any code is checked, even a valid one")
        void lockedAccountIsRefusedBeforeTheCode() throws Exception {
            String secret = TotpUtil.generateSecret();
            Users user = pendingLoginFor(secret);
            user.setLockedUntil(LocalDateTime.now().plusMinutes(10));
            String code = currentCode(secret);

            assertThrows(LockedException.class, () -> twoFactorAuthService.verifyLogin("pending-token", code));

            verify(recoveryCodeRepository, never()).findByUserIdAndUsedAtIsNull(any());
            verify(jwtUtils, never()).generateToken(any(Users.class));
        }

        @Test
        @DisplayName("the same TOTP code is accepted once: replaying it fails and counts as a wrong attempt")
        void sameCodeIsAcceptedOnce() throws Exception {
            String secret = TotpUtil.generateSecret();
            Users user = pendingLoginFor(secret);
            when(jwtUtils.generateToken(user)).thenReturn("real-access-token");
            when(refreshTokenService.createRefreshToken(user)).thenReturn("real-refresh-token");
            when(recoveryCodeRepository.findByUserIdAndUsedAtIsNull(uid(1))).thenReturn(List.of());
            String code = currentCode(secret);

            twoFactorAuthService.verifyLogin("pending-token", code);
            assertNotNull(user.getTotpLastUsedStep());

            assertThrows(BadCredentialsException.class, () -> twoFactorAuthService.verifyLogin("pending-token", code));
            assertEquals(1, user.getFailedLoginAttempts());
        }

        @Test
        @DisplayName("a code from a time step before the last one used is refused")
        void olderStepIsRefused() throws Exception {
            String secret = TotpUtil.generateSecret();
            Users user = pendingLoginFor(secret);
            long currentStep = Instant.now().getEpochSecond() / 30;
            user.setTotpLastUsedStep(currentStep);
            when(recoveryCodeRepository.findByUserIdAndUsedAtIsNull(uid(1))).thenReturn(List.of());
            String previous = codeAt(secret, currentStep - 1);

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("pending-token", previous));
        }

        @Test
        @DisplayName("a successful 2FA step starts the failed-attempt count again")
        void successResetsTheCount() throws Exception {
            String secret = TotpUtil.generateSecret();
            Users user = pendingLoginFor(secret);
            user.setFailedLoginAttempts(3);
            when(jwtUtils.generateToken(user)).thenReturn("real-access-token");
            when(refreshTokenService.createRefreshToken(user)).thenReturn("real-refresh-token");

            twoFactorAuthService.verifyLogin("pending-token", currentCode(secret));

            assertEquals(0, user.getFailedLoginAttempts());
            verify(usersRepository).save(user);
        }

        @Test
        @DisplayName("rejects when the resolved user has 2FA enabled but no secret was ever stored")
        void shouldRejectWhenEnabledWithoutSecret() {
            Users user = Users.builder().username(USERNAME).totpEnabled(true).build();

            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(ORG_ID);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.of(user));

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("pending-token", "123456"));
        }

        @Test
        @DisplayName("rejects when no user matches the token's identity")
        void shouldRejectWhenUserNotFound() {
            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(ORG_ID);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.empty());

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("pending-token", "123456"));
        }
    }

    @Nested
    @DisplayName("verifyCurrentCode (a signed-in user confirming again)")
    class VerifyCurrentCode {

        private Users withTwoFactor(String secret) {
            return Users.builder().id(uid(1)).username(USERNAME).totpEnabled(true)
                    .totpSecretEncrypted("ENC(" + secret + ")").build();
        }

        @Test
        @DisplayName("a current TOTP code is accepted once, and its step remembered")
        void currentCodeOnce() throws Exception {
            String secret = TotpUtil.generateSecret();
            Users user = withTwoFactor(secret);
            String code = currentCode(secret);

            assertTrue(twoFactorAuthService.verifyCurrentCode(user, code));
            assertNotNull(user.getTotpLastUsedStep());
            verify(usersRepository).save(user);

            assertFalse(twoFactorAuthService.verifyCurrentCode(user, code));
        }

        @Test
        @DisplayName("a code of a later time step than the last one used is accepted")
        void laterStepAccepted() throws Exception {
            String secret = TotpUtil.generateSecret();
            Users user = withTwoFactor(secret);
            long now = Instant.now().getEpochSecond() / 30;
            user.setTotpLastUsedStep(now - 2);

            assertTrue(twoFactorAuthService.verifyCurrentCode(user, codeAt(secret, now)));
        }

        @Test
        @DisplayName("an unused recovery code is accepted and spent")
        void recoveryCodeIsSpent() {
            Users user = withTwoFactor(TotpUtil.generateSecret());
            TotpRecoveryCode recovery = TotpRecoveryCode.builder().id(uid(9)).user(user).codeHash("hash").build();
            when(recoveryCodeRepository.findByUserIdAndUsedAtIsNull(uid(1))).thenReturn(List.of(recovery));
            when(passwordEncoder.matches("ABCD-1234", "hash")).thenReturn(true);

            assertTrue(twoFactorAuthService.verifyCurrentCode(user, "ABCD-1234"));
            assertNotNull(recovery.getUsedAt());
            verify(recoveryCodeRepository).save(recovery);
        }

        @Test
        @DisplayName("a wrong code is refused and nothing is saved")
        void wrongCode() {
            Users user = withTwoFactor(TotpUtil.generateSecret());
            TotpRecoveryCode other = TotpRecoveryCode.builder().id(uid(9)).user(user).codeHash("hash").build();
            when(recoveryCodeRepository.findByUserIdAndUsedAtIsNull(uid(1))).thenReturn(List.of(other));
            when(passwordEncoder.matches("000000", "hash")).thenReturn(false);

            assertFalse(twoFactorAuthService.verifyCurrentCode(user, "000000"));
            assertNull(other.getUsedAt());
            verify(usersRepository, never()).save(any());
        }

        @Test
        @DisplayName("no code, or 2FA not active (or without a secret): false, without decrypting anything")
        void nothingToCheck() {
            Users user = withTwoFactor(TotpUtil.generateSecret());
            Users off = Users.builder().id(uid(2)).username(USERNAME).build();
            Users noSecret = Users.builder().id(uid(3)).username(USERNAME).totpEnabled(true).build();

            assertFalse(twoFactorAuthService.verifyCurrentCode(user, null));
            assertFalse(twoFactorAuthService.verifyCurrentCode(user, "  "));
            assertFalse(twoFactorAuthService.verifyCurrentCode(off, "123456"));
            assertFalse(twoFactorAuthService.verifyCurrentCode(noSecret, "123456"));
            verify(totpEncryptionService, never()).decrypt(anyString());
        }
    }

    @Nested
    @DisplayName("tokens and states that identify nobody")
    class Refusals {

        @Test
        @DisplayName("confirming while 2FA is already on is refused")
        void confirmWhenAlreadyOn() {
            authenticateAs(USERNAME);
            Users user = Users.builder().username(USERNAME).totpEnabled(true).totpSecretEncrypted("ENC(OLD)").build();
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, TENANT)).thenReturn(Optional.of(user));

            IllegalArgumentException refused =
                    assertThrows(IllegalArgumentException.class, () -> twoFactorAuthService.confirm("123456"));
            assertEquals("La verifica in 2 passaggi è già attiva", refused.getMessage());
        }

        @Test
        @DisplayName("a setup token without an organization is refused before any lookup")
        void setupTokenWithoutOrganization() {
            when(jwtUtils.isMfaSetupToken("setup-token")).thenReturn(true);
            when(jwtUtils.getOrganizationIdFromToken("setup-token")).thenReturn(null);

            assertThrows(BadCredentialsException.class, () -> twoFactorAuthService.enrollSetup("setup-token"));
            verify(usersRepository, never()).findByUsernameAndOrganizationId(anyString(), any());
        }

        @Test
        @DisplayName("a setup token of an account deleted meanwhile is refused")
        void setupTokenOfAGoneAccount() {
            when(jwtUtils.isMfaSetupToken("setup-token")).thenReturn(true);
            when(jwtUtils.getOrganizationIdFromToken("setup-token")).thenReturn(ORG_ID);
            when(jwtUtils.getUsernameFromToken("setup-token")).thenReturn(USERNAME);
            when(usersRepository.findByUsernameAndOrganizationId(USERNAME, ORG_ID)).thenReturn(Optional.empty());

            assertThrows(BadCredentialsException.class, () -> twoFactorAuthService.enrollSetup("setup-token"));
        }

        @Test
        @DisplayName("an MFA token without an organization is refused before any lookup")
        void mfaTokenWithoutOrganization() {
            when(jwtUtils.isMfaPendingToken("pending-token")).thenReturn(true);
            when(jwtUtils.getUsernameFromToken("pending-token")).thenReturn(USERNAME);
            when(jwtUtils.getOrganizationIdFromToken("pending-token")).thenReturn(null);

            assertThrows(BadCredentialsException.class,
                    () -> twoFactorAuthService.verifyLogin("pending-token", "123456"));
            verify(usersRepository, never()).findByUsernameAndOrganizationId(anyString(), any());
        }
    }

    @Test
    @DisplayName("resolveCurrentUser throws when there is no authenticated user")
    void shouldThrowWhenNotAuthenticated() {
        assertThrows(UserNotFoundException.class, () -> twoFactorAuthService.status());
    }
}
