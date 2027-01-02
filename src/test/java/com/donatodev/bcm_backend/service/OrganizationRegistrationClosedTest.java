package com.donatodev.bcm_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import com.donatodev.bcm_backend.auth.SessionIssuer;
import com.donatodev.bcm_backend.dto.RequestOrigin;
import com.donatodev.bcm_backend.repository.PendingRegistrationRepository;
import com.donatodev.bcm_backend.security.SecurityEvents;

/**
 * With the switch off (production's default), none of the three steps does
 * anything: no pending row, no email, no organization, even for a
 * registration started before the switch was turned off.
 */
class OrganizationRegistrationClosedTest {

    private final RequestOrigin origin = new RequestOrigin("127.0.0.1", "test-agent");

    private PendingRegistrationRepository pendingRepository;
    private OrganizationService organizationService;
    private IEmailService emailService;
    private SessionIssuer sessionIssuer;
    private OrganizationRegistrationService service;

    @BeforeEach
    void setUp() {
        pendingRepository = mock(PendingRegistrationRepository.class);
        organizationService = mock(OrganizationService.class);
        emailService = mock(IEmailService.class);
        sessionIssuer = mock(SessionIssuer.class);
        service = new OrganizationRegistrationService(pendingRepository, organizationService,
                mock(PasswordEncoder.class), emailService, sessionIssuer,
                mock(SecurityEvents.class), mock(PasswordStrengthService.class), false);
    }

    @Test
    void refusesANewRegistration() {
        assertClosed(() -> service.start(null, origin));
    }

    @Test
    void refusesToResendACode() {
        assertClosed(() -> service.resend("pending-registration-id"));
    }

    @Test
    void refusesToConfirmARegistrationStartedEarlier() {
        assertClosed(() -> service.confirm("pending-registration-id", "123456", origin));
    }

    private void assertClosed(Runnable step) {
        assertThatThrownBy(step::run)
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(ex.getReason())
                            .isEqualTo(OrganizationRegistrationService.REGISTRATION_CLOSED);
                });
        verifyNoInteractions(pendingRepository, organizationService, emailService, sessionIssuer);
    }
}
