package com.donatodev.bcm_backend.auth;

import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.security.SecurityEvents;
import com.donatodev.bcm_backend.service.IEmailService;

/**
 * OWASP Authentication and Session Management Cheat Sheet: suspicious sign-ins
 * are recorded, and a locked account's owner is told.
 */
class LoginAttemptMonitorTest {

    private static final UUID ORG = UUID.randomUUID();

    private final SecurityEvents events = mock(SecurityEvents.class);
    private final IEmailService email = mock(IEmailService.class);
    /** Runs the mail at once, on the test's thread. */
    private final LoginAttemptMonitor monitor = new LoginAttemptMonitor(events, email, Runnable::run);

    private static Users user(String username, String address) {
        return Users.builder().username(username).organization(Organization.builder().id(ORG).build())
                .manager(address == null ? null : Managers.builder().email(address).build()).build();
    }

    @Test
    @DisplayName("a wrong password and a wrong code are recorded against the account and its organization")
    void failuresAreRecorded() {
        Users anna = user("anna", "anna@example.com");

        monitor.passwordFailed(anna);
        monitor.codeFailed(anna);

        verify(events).recordFor(SecurityEvents.Type.LOGIN_FAILED, "anna", ORG, null);
        verify(events).recordFor(SecurityEvents.Type.MFA_FAILED, "anna", ORG, null);
        verify(email, never()).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a lock is recorded and its owner gets an email, the name escaped")
    void lockIsToldByEmail() {
        monitor.locked(user("<b>anna</b>", "anna@example.com"));

        verify(events).recordFor(eq(SecurityEvents.Type.ACCOUNT_LOCKED), eq("<b>anna</b>"), eq(ORG), anyString());
        verify(email).sendEmail(eq("anna@example.com"), eq(LoginAttemptMonitor.LOCKED_SUBJECT),
                org.mockito.ArgumentMatchers.argThat(body -> body.contains("&lt;b&gt;anna&lt;/b&gt;")
                        && body.contains(LoginLockout.LOCKOUT_MINUTES + " minuti")));
    }

    @Test
    @DisplayName("an account with no address is still recorded, and no email is attempted")
    void noAddressNoEmail() {
        monitor.locked(user("anna", null));
        monitor.locked(user("anna", " "));

        verify(email, never()).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a failed or dropped email never fails the login that caused it")
    void mailFailuresAreContained() {
        doThrow(new IllegalStateException("smtp down")).when(email).sendEmail(anyString(), anyString(), anyString());
        monitor.locked(user("anna", "anna@example.com"));

        Executor full = command -> {
            throw new RejectedExecutionException("full");
        };
        new LoginAttemptMonitor(events, email, full).locked(user("bob", "bob@example.com"));

        assertThat(LoginAttemptMonitor.lockedEmailBody("x")).contains("password");
    }

    @Test
    @DisplayName("the locked account's name reaches the email encoded, never as markup")
    void usernameIsEncoded() {
        assertThat(LoginAttemptMonitor.lockedEmailBody("<b onmouseover=\"x\">bob</b>"))
                .doesNotContain("<b onmouseover")
                .contains("&lt;b onmouseover=&quot;x&quot;&gt;bob&lt;/b&gt;");
    }

    @Test
    @DisplayName("a mail thread that does not stop within ten seconds is stopped by force")
    void slowThreadIsStoppedByForce() throws InterruptedException {
        ExecutorService slow = mock(ExecutorService.class);
        when(slow.awaitTermination(10, TimeUnit.SECONDS)).thenReturn(false);

        new LoginAttemptMonitor(events, email, slow).shutdown();

        verify(slow).shutdownNow();
    }

    @Test
    @DisplayName("an account without an organization (a platform one) is recorded with none")
    void noOrganization() {
        monitor.passwordFailed(Users.builder().username("root-op").build());

        verify(events).recordFor(SecurityEvents.Type.LOGIN_FAILED, "root-op", null, null);
    }

    @Test
    @DisplayName("an executor it was given is not its to stop")
    void givenExecutorIsLeftAlone() throws InterruptedException {
        monitor.shutdown();
        verify(events, never()).recordFor(any(), any(), any(), any());
    }
}
