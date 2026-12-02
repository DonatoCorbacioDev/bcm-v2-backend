package com.donatodev.bcm_backend.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.exception.OrganizationNotFoundException;
import com.donatodev.bcm_backend.repository.OrganizationDeletionCodeRepository;
import com.donatodev.bcm_backend.repository.OrganizationRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;

/**
 * The paths OrganizationDeletionControllerTest can't reach over HTTP: the
 * controller tests always log in as a user that belongs to an organization.
 */
@ExtendWith(MockitoExtension.class)
class OrganizationDeletionServiceTest {

    @Mock private OrganizationRepository organizationRepository;
    @Mock private OrganizationDeletionCodeRepository codeRepository;
    @Mock private UsersRepository usersRepository;
    @Mock private CurrentUserResolver currentUserResolver;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private IEmailService emailService;
    @Mock private AuditLogService auditLogService;

    @InjectMocks private OrganizationDeletionService deletionService;

    @Test
    @DisplayName("A user without an organization cannot ask for a deletion, and nothing is touched")
    void userWithoutOrganizationCannotRequestDeletion() {
        when(currentUserResolver.resolve()).thenReturn(Users.builder().username("orphan").build());

        assertThrows(OrganizationNotFoundException.class, () -> deletionService.request("password", "Acme"));

        verifyNoInteractions(passwordEncoder, codeRepository, emailService, organizationRepository);
    }

    @Test
    @DisplayName("Calling off a deletion tells every admin; one notice failing stops neither the others nor the cancel")
    void cancelSurvivesAFailingNotice() {
        Organization org = Organization.builder().id(com.donatodev.bcm_backend.support.TestIds.uid(9)).name("Acme")
                .deletionScheduledFor(java.time.LocalDateTime.now().plusDays(30)).build();
        Users anna = Users.builder().username("anna").organization(org)
                .manager(Managers.builder().email("anna@acme.example").build()).build();
        Users luca = Users.builder().username("luca").organization(org)
                .manager(Managers.builder().email("luca@acme.example").build()).build();
        when(currentUserResolver.resolve()).thenReturn(anna);
        when(usersRepository.findByOrganizationIdAndRoleRole(org.getId(), "ADMIN")).thenReturn(java.util.List.of(anna, luca));
        doThrow(new IllegalStateException("smtp down")).when(emailService)
                .sendOrganizationDeletionCancelled("anna@acme.example", "Acme", "anna");

        assertDoesNotThrow(() -> deletionService.cancel());

        assertNull(org.getDeletionScheduledFor());
        verify(emailService).sendOrganizationDeletionCancelled("luca@acme.example", "Acme", "anna");
    }
}
