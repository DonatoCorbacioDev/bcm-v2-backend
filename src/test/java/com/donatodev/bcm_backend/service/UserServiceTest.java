package com.donatodev.bcm_backend.service;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import java.time.LocalDateTime;
import java.time.Month;
import java.util.List;
import java.util.Optional;

import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import com.donatodev.bcm_backend.config.TenantContext;
import com.donatodev.bcm_backend.dto.UserDTO;
import com.donatodev.bcm_backend.dto.UserProfileDTO;
import com.donatodev.bcm_backend.entity.InviteToken;
import com.donatodev.bcm_backend.entity.Managers;
import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.Users;
import com.donatodev.bcm_backend.exception.UserNotFoundException;
import com.donatodev.bcm_backend.mapper.UserMapper;
import com.donatodev.bcm_backend.repository.InviteTokenRepository;
import com.donatodev.bcm_backend.repository.ManagersRepository;
import com.donatodev.bcm_backend.repository.RolesRepository;
import com.donatodev.bcm_backend.repository.UsersRepository;
import com.donatodev.bcm_backend.util.TokenHash;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;


/**
 * Unit tests for {@link UserService}.
 * <p>
 * This class verifies core user management logic, including:
 * <ul>
 * <li>Retrieving all users and individual users by ID</li>
 * <li>Creating, updating, and deleting users</li>
 * <li>Fetching the current authenticated user's profile</li>
 * <li>Updating user passwords and validating uniqueness constraints</li>
 * <li>Finding users by manager email</li>
 * </ul>
 * <p>
 * Uses {@code Mockito} for mocking dependencies and simulates security context
 * via {@link SecurityContextHolder} for role-based operations.
 */
@ExtendWith(MockitoExtension.class)
@ActiveProfiles("test")
class UserServiceTest {

    /** The organization every request carries (its token's); a test that needs another sets its own. */
    private static final UUID TENANT = uid(1);

    @BeforeEach
    void enterTenant() {
        TenantContext.set(TENANT);
    }

    @AfterEach
    @SuppressWarnings("unused")
    void clearContext() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @Mock
    private UsersRepository usersRepository;

    @Mock
    private UserMapper userMapper;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private ManagersRepository managersRepository;

    @Mock
    private RolesRepository rolesRepository;

    @Mock
    private InviteTokenRepository inviteTokenRepository;



    @Mock
    private SessionRevocationService sessionRevocationService;

    @Mock
    private AuditLogService auditLogService;

    // Its own rules are PasswordStrengthServiceTest's; here only the length rule runs, as before.
    @Mock
    private PasswordStrengthService passwordStrength;

    // ReauthenticationTest covers it; here it lets every change through.
    @Mock
    private com.donatodev.bcm_backend.auth.ReauthenticationService reauthenticationService;

    @Mock
    private IEmailService emailService;

    @InjectMocks
    private UserService userService;

    @Nested
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @DisplayName("Unit Test: UserService")
    @SuppressWarnings("unused")
    class VerifyUserService {

        /**
         * Test: Retrieve all users from repository and convert to DTO list.
         * Verifies correct mapping and list size.
         */
        @Test
        @Order(1)
        @DisplayName("Get all users")
        void shouldGetAllUsers() {
            Users user = Users.builder().id(uid(1)).username("admin").build();
            UserDTO dto = new UserDTO(uid(1), "admin", "password1", uid(1), uid(1), null, null);

            when(usersRepository.findAllByOrganizationId(TENANT)).thenReturn(List.of(user));
            when(userMapper.toDTO(user)).thenReturn(dto);

            List<UserDTO> result = userService.getAllUsers();

            assertEquals(1, result.size());
            assertEquals("admin", result.get(0).username());
        }

        /**
         * Test: Retrieve a single user by ID and map to DTO. Verifies username
         * is correctly returned.
         */
        @Test
        @Order(2)
        @DisplayName("Get user by ID")
        void shouldGetUserById() {
            Users user = Users.builder().id(uid(1)).username("admin").build();
            UserDTO dto = new UserDTO(uid(1), "admin", "password1", uid(1), uid(1), null, null);

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(userMapper.toDTO(user)).thenReturn(dto);

            UserDTO result = userService.getUserById(uid(1));

            assertEquals("admin", result.username());
        }

        /**
         * Test: Throw UserNotFoundException when user ID does not exist.
         */
        @Test
        @Order(3)
        @DisplayName("Get user by ID throws if not found")
        void shouldThrowIfUserNotFound() {
            when(usersRepository.findByIdAndOrganizationId(uid(999), TENANT)).thenReturn(Optional.empty());
            UUID id999 = uid(999);
            UserNotFoundException ex
                    = assertThrows(UserNotFoundException.class, () -> userService.getUserById(id999));
            assertEquals("Utente ID " + uid(999) + " non trovato", ex.getMessage());
        }

        /**
         * Test: Successfully create a new user. Ensures username uniqueness,
         * password encoding, and correct DTO result.
         */
        @Test
        @Order(4)
        @DisplayName("Create user successfully")
        void shouldCreateUser() {
            UserDTO dto = new UserDTO(null, "user1", "plainpass", uid(1), uid(1), null, null);
            Users user = Users.builder().username("user1").build();
            Users saved = Users.builder().id(uid(1)).username("user1").build();
            UserDTO savedDTO = new UserDTO(uid(1), "user1", null, uid(1), uid(1), null, null);

            when(usersRepository.existsByUsername("user1")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("plainpass")).thenReturn("encodedpass");
            when(usersRepository.save(user)).thenReturn(saved);
            when(userMapper.toDTO(saved)).thenReturn(savedDTO);

            UserDTO result = userService.createUser(dto);

            assertEquals(uid(1), result.id());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Creating a user derives the organization from its manager,
         * since users.organization_id is NOT NULL — without this, the insert
         * fails with a DB-level constraint violation on every request.
         */
        @Test
        @Order(16)
        @DisplayName("Create user sets organization from manager")
        void shouldSetOrganizationFromManagerOnCreate() {
            Organization organization = Organization.builder().id(TENANT).name("Acme").build();
            Managers manager = Managers.builder().id(uid(1)).organization(organization).build();
            UserDTO dto = new UserDTO(null, "user1", "plainpass", uid(1), uid(1), null, null);
            Users user = Users.builder().username("user1").manager(manager).build();
            Users saved = Users.builder().id(uid(1)).username("user1").manager(manager).organization(organization).build();
            UserDTO savedDTO = new UserDTO(uid(1), "user1", null, uid(1), uid(1), null, null);

            when(usersRepository.existsByUsername("user1")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("plainpass")).thenReturn("encodedpass");
            when(usersRepository.save(user)).thenReturn(saved);
            when(userMapper.toDTO(saved)).thenReturn(savedDTO);

            userService.createUser(dto);

            assertEquals(organization, user.getOrganization());
        }

        /**
         * Test: Creating a user for a manager belonging to a different
         * organization than the caller's tenant must be rejected -
         * userMapper.toEntity() resolves the manager by ID without tenant
         * scoping, so this check is the only thing preventing an admin from
         * attaching a new user to another organization's manager.
         */
        @Test
        @Order(17)
        @DisplayName("Create user rejects manager from a different organization")
        void shouldRejectCreateUserWithCrossTenantManager() {
            Organization callerOrg = Organization.builder().id(uid(9)).name("Acme").build();
            Organization otherOrg = Organization.builder().id(uid(42)).name("Other Corp").build();
            Managers foreignManager = Managers.builder().id(uid(1)).organization(otherOrg).build();
            UserDTO dto = new UserDTO(null, "user1", "plainpass", uid(1), uid(1), null, null);
            Users user = Users.builder().username("user1").manager(foreignManager).build();

            when(usersRepository.existsByUsername("user1")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("plainpass")).thenReturn("encodedpass");

            try {
                TenantContext.set(callerOrg.getId());
                IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                        () -> userService.createUser(dto));
                assertEquals("ID manager non trovato", ex.getMessage());
            } finally {
                TenantContext.clear();
            }

            verify(usersRepository, never()).save(any(Users.class));
        }

        /**
         * Test: Creating a user for a manager in the same organization as the
         * caller must succeed - the tenant check in createUser() must only
         * reject a mismatch, not every authenticated request.
         */
        @Test
        @Order(18)
        @DisplayName("Create user accepts manager from the caller's own organization")
        void shouldAllowCreateUserWithSameTenantManager() {
            Organization callerOrg = Organization.builder().id(uid(9)).name("Acme").build();
            Managers sameOrgManager = Managers.builder().id(uid(1)).organization(callerOrg).build();
            UserDTO dto = new UserDTO(null, "user1", "plainpass", uid(1), uid(1), null, null);
            Users user = Users.builder().username("user1").manager(sameOrgManager).build();
            Users saved = Users.builder().id(uid(1)).username("user1").manager(sameOrgManager).organization(callerOrg).build();
            UserDTO savedDTO = new UserDTO(uid(1), "user1", null, uid(1), uid(1), null, null);

            when(usersRepository.existsByUsername("user1")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("plainpass")).thenReturn("encodedpass");
            when(usersRepository.save(user)).thenReturn(saved);
            when(userMapper.toDTO(saved)).thenReturn(savedDTO);

            try {
                TenantContext.set(callerOrg.getId());
                UserDTO result = userService.createUser(dto);
                assertEquals(uid(1), result.id());
            } finally {
                TenantContext.clear();
            }

            verify(usersRepository).save(user);
        }

        @Test
        @Order(18)
        @DisplayName("Create user rejects a manager that belongs to no organization")
        void shouldRejectCreateUserWithManagerWithoutOrganization() {
            Managers orphan = Managers.builder().id(uid(3)).build();
            UserDTO dto = new UserDTO(null, "user3", "plainpass", uid(3), uid(1), null, null);
            Users user = Users.builder().username("user3").manager(orphan).build();

            when(usersRepository.existsByUsername("user3")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("plainpass")).thenReturn("encodedpass");

            assertThrows(IllegalArgumentException.class, () -> userService.createUser(dto));
            verify(usersRepository, never()).save(any(Users.class));
        }

        @Test
        @Order(18)
        @DisplayName("Create user without a manager joins the caller's organization and ignores a client-supplied id")
        void shouldCreateUserWithoutManagerInCallerOrganization() {
            UserDTO dto = new UserDTO(uid(99), "user2", "plainpass", null, uid(1), null, null);
            Users user = Users.builder().id(uid(99)).username("user2").build();
            UserDTO savedDTO = new UserDTO(uid(2), "user2", null, null, uid(1), null, null);

            when(usersRepository.existsByUsername("user2")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("plainpass")).thenReturn("encodedpass");
            when(usersRepository.save(user)).thenReturn(user);
            when(userMapper.toDTO(user)).thenReturn(savedDTO);

            userService.createUser(dto);

            ArgumentCaptor<Users> saved = ArgumentCaptor.forClass(Users.class);
            verify(usersRepository).save(saved.capture());
            assertNull(saved.getValue().getId());
            assertEquals(TENANT, saved.getValue().getOrganization().getId());
        }

        /**
         * Test: Update an existing user with new data and return updated DTO.
         * Verifies manager and role associations.
         */
        @Test
        @Order(5)
        @DisplayName("Update user successfully")
        void shouldUpdateUser() {
            Users user = Users.builder().id(uid(1)).username("olduser").build();
            Managers manager = Managers.builder().id(uid(2)).build();
            Roles role = Roles.builder().id(uid(3)).role("MANAGER").build();
            UserDTO dto = new UserDTO(uid(1), "updatedUser", "newpass12", uid(2), uid(3), null, null);
            UserDTO resultDTO = new UserDTO(uid(1), "updatedUser", null, uid(2), uid(3), null, null);

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(passwordEncoder.encode("newpass12")).thenReturn("encodedpass");
            when(managersRepository.findByIdAndOrganizationId(uid(2), TENANT)).thenReturn(Optional.of(manager));
            when(rolesRepository.findById(uid(3))).thenReturn(Optional.of(role));
            when(usersRepository.save(user)).thenReturn(user);
            when(userMapper.toDTO(user)).thenReturn(resultDTO);

            UserDTO result = userService.updateUser(uid(1), dto);

            assertEquals("updatedUser", result.username());
            verify(usersRepository).save(user);
            verify(sessionRevocationService).credentialsChanged(user);
        }

        @Test
        @DisplayName("Update user without a password keeps the current one (no null hash)")
        void shouldKeepPasswordWhenUpdateHasNone() {
            Managers manager = Managers.builder().id(uid(2)).build();
            Roles role = Roles.builder().id(uid(3)).role("MANAGER").build();
            Users user = Users.builder().id(uid(1)).username("olduser").passwordHash("current-hash")
                    .manager(manager).role(role).build();
            UserDTO dto = new UserDTO(uid(1), "updatedUser", null, uid(2), uid(3), null, null);

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(managersRepository.findByIdAndOrganizationId(uid(2), TENANT)).thenReturn(Optional.of(manager));
            when(rolesRepository.findById(uid(3))).thenReturn(Optional.of(role));
            when(usersRepository.save(user)).thenReturn(user);
            when(userMapper.toDTO(user)).thenReturn(dto);

            userService.updateUser(uid(1), dto);

            assertEquals("current-hash", user.getPasswordHash());
            verify(passwordEncoder, never()).encode(any());
            // Same credentials: the user's sessions stay open.
            verify(sessionRevocationService, never()).credentialsChanged(any());
        }

        @Test
        @DisplayName("Relinking a manager account to another manager asks the caller's password again and ends that user's sessions")
        void relinkAsksPasswordAndEndsSessions() {
            signedInAs("boss");
            Roles managerRole = Roles.builder().id(uid(3)).role("MANAGER").build();
            Managers current = Managers.builder().id(uid(2)).build();
            Managers attacker = Managers.builder().id(uid(9)).build();
            Users user = Users.builder().id(uid(1)).username("bob").passwordHash("h").manager(current).role(managerRole).build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(managersRepository.findByIdAndOrganizationId(uid(9), TENANT)).thenReturn(Optional.of(attacker));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUserPartial(uid(1), null, null, uid(9), null);

            verify(reauthenticationService).require();
            verify(sessionRevocationService).credentialsChanged(user);
        }

        @Test
        @DisplayName("Relinking another administrator is refused: it would redirect its password resets")
        void relinkOfAnotherAdminIsRefused() {
            signedInAs("boss");
            Roles adminRole = Roles.builder().id(uid(4)).role("ADMIN").build();
            Users other = Users.builder().id(uid(1)).username("other-admin").passwordHash("h")
                    .manager(Managers.builder().id(uid(2)).build()).role(adminRole).build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(other));
            when(managersRepository.findByIdAndOrganizationId(uid(9), TENANT))
                    .thenReturn(Optional.of(Managers.builder().id(uid(9)).build()));

            UUID id = uid(1);
            UUID managerId = uid(9);
            assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> userService.updateUserPartial(id, null, null, managerId, null));
            verify(reauthenticationService, never()).require();
            verify(usersRepository, never()).save(any());
        }

        @Test
        @DisplayName("A role change without the caller's password again is refused (428) and nothing is saved")
        void roleChangeNeedsReauth() {
            signedInAs("boss");
            Roles managerRole = Roles.builder().id(uid(3)).role("MANAGER").build();
            Roles adminRole = Roles.builder().id(uid(4)).role("ADMIN").build();
            Users user = Users.builder().id(uid(1)).username("bob").passwordHash("h").role(managerRole).build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(rolesRepository.findByRole("ADMIN")).thenReturn(Optional.of(adminRole));
            doThrow(new com.donatodev.bcm_backend.exception.ReauthenticationRequiredException("x"))
                    .when(reauthenticationService).require();

            UUID id = uid(1);
            assertThrows(com.donatodev.bcm_backend.exception.ReauthenticationRequiredException.class,
                    () -> userService.updateUserPartial(id, null, "ADMIN", null, null));
            assertEquals("MANAGER", user.getRole().getRole());
            verify(usersRepository, never()).save(any());
        }

        @Test
        @DisplayName("The organization's last administrator cannot be demoted")
        void lastAdminKeepsTheRole() {
            signedInAs("boss");
            Organization org = Organization.builder().id(TENANT).build();
            Roles adminRole = Roles.builder().id(uid(4)).role("ADMIN").build();
            Roles managerRole = Roles.builder().id(uid(3)).role("MANAGER").build();
            Users boss = Users.builder().id(uid(1)).username("boss").passwordHash("h").role(adminRole).organization(org).build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(boss));
            when(rolesRepository.findByRole("MANAGER")).thenReturn(Optional.of(managerRole));
            when(usersRepository.findByOrganizationIdAndRoleRole(TENANT, "ADMIN")).thenReturn(List.of(boss));

            UUID id = uid(1);
            assertThrows(IllegalArgumentException.class, () -> userService.updateUserPartial(id, null, "MANAGER", null, null));
            verify(usersRepository, never()).save(any());
        }

        @Test
        @DisplayName("Creating a user with a password asks the creator's password again")
        void createUserAsksPassword() {
            doThrow(new com.donatodev.bcm_backend.exception.ReauthenticationRequiredException("x"))
                    .when(reauthenticationService).require();
            UserDTO dto = new UserDTO(null, "newbie", "Faro-Mareggiata-58", uid(2), uid(3), null, null);

            assertThrows(com.donatodev.bcm_backend.exception.ReauthenticationRequiredException.class,
                    () -> userService.createUser(dto));
            verify(usersRepository, never()).save(any());
        }

        private void signedInAs(String username) {
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(username, null, List.of()));
        }

        @Test
        @DisplayName("A blank password in an update is no password: the current one stays, sessions stay open")
        void blankPasswordIsNoPassword() {
            Managers manager = Managers.builder().id(uid(2)).build();
            Roles role = Roles.builder().id(uid(3)).role("MANAGER").build();
            Users user = Users.builder().id(uid(1)).username("bob").passwordHash("current-hash").manager(manager).role(role).build();
            UserDTO dto = new UserDTO(uid(1), "bob", "   ", uid(2), uid(3), null, null);
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(managersRepository.findByIdAndOrganizationId(uid(2), TENANT)).thenReturn(Optional.of(manager));
            when(rolesRepository.findById(uid(3))).thenReturn(Optional.of(role));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUser(uid(1), dto);

            assertEquals("current-hash", user.getPasswordHash());
            verify(sessionRevocationService, never()).credentialsChanged(any());
            verify(reauthenticationService, never()).require();
        }

        @Test
        @DisplayName("Granting the right to approve contracts is a change of privilege: it asks the password again")
        void approverRightIsAPrivilege() {
            signedInAs("boss");
            Managers manager = Managers.builder().id(uid(2)).build();
            Roles role = Roles.builder().id(uid(3)).role("MANAGER").build();
            Users user = Users.builder().id(uid(1)).username("bob").passwordHash("h").manager(manager).role(role).build();
            UserDTO dto = new UserDTO(uid(1), "bob", null, uid(2), uid(3), null, null, true);
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(managersRepository.findByIdAndOrganizationId(uid(2), TENANT)).thenReturn(Optional.of(manager));
            when(rolesRepository.findById(uid(3))).thenReturn(Optional.of(role));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUser(uid(1), dto);

            verify(reauthenticationService).require();
            assertTrue(user.isCanApproveContracts());
        }

        @Test
        @DisplayName("An administrator moves their own account to another manager: asked the password, their session stays")
        void adminRelinksThemselves() {
            signedInAs("boss");
            Roles adminRole = Roles.builder().id(uid(4)).role("ADMIN").build();
            Managers mine = Managers.builder().id(uid(9)).build();
            Users boss = Users.builder().id(uid(1)).username("boss").passwordHash("h")
                    .manager(Managers.builder().id(uid(2)).build()).role(adminRole).build();
            UserDTO dto = new UserDTO(uid(1), "boss", null, uid(9), uid(4), null, null);
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(boss));
            when(managersRepository.findByIdAndOrganizationId(uid(9), TENANT)).thenReturn(Optional.of(mine));
            when(rolesRepository.findById(uid(4))).thenReturn(Optional.of(adminRole));
            when(usersRepository.save(boss)).thenReturn(boss);

            userService.updateUser(uid(1), dto);

            verify(reauthenticationService).require();
            verify(sessionRevocationService, never()).credentialsChanged(any());
            assertEquals(uid(9), boss.getManager().getId());
        }

        @Test
        @DisplayName("A manager relinks their own account: no session of theirs is ended")
        void managerRelinksThemselves() {
            signedInAs("bob");
            Roles managerRole = Roles.builder().id(uid(3)).role("MANAGER").build();
            Users bob = Users.builder().id(uid(1)).username("bob").passwordHash("h")
                    .manager(Managers.builder().id(uid(2)).build()).role(managerRole).build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(bob));
            when(managersRepository.findByIdAndOrganizationId(uid(9), TENANT))
                    .thenReturn(Optional.of(Managers.builder().id(uid(9)).build()));
            when(usersRepository.save(bob)).thenReturn(bob);

            userService.updateUserPartial(uid(1), null, null, uid(9), null);

            verify(sessionRevocationService, never()).credentialsChanged(any());
        }

        @Test
        @DisplayName("An administrator can be demoted while another remains, or when not tied to an organization")
        void demotionWithAnotherAdmin() {
            signedInAs("boss");
            Organization org = Organization.builder().id(TENANT).build();
            Roles adminRole = Roles.builder().id(uid(4)).role("ADMIN").build();
            Roles managerRole = Roles.builder().id(uid(3)).role("MANAGER").build();
            Users anna = Users.builder().id(uid(1)).username("anna").passwordHash("h").role(adminRole).organization(org).build();
            Users boss = Users.builder().id(uid(5)).username("boss").role(adminRole).organization(org).build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(anna));
            when(rolesRepository.findByRole("MANAGER")).thenReturn(Optional.of(managerRole));
            when(usersRepository.findByOrganizationIdAndRoleRole(TENANT, "ADMIN")).thenReturn(List.of(anna, boss));
            when(usersRepository.save(anna)).thenReturn(anna);

            userService.updateUserPartial(uid(1), null, "MANAGER", null, null);
            assertEquals("MANAGER", anna.getRole().getRole());

            Users orphan = Users.builder().id(uid(6)).username("old-admin").passwordHash("h").role(adminRole).build();
            when(usersRepository.findByIdAndOrganizationId(uid(6), TENANT)).thenReturn(Optional.of(orphan));
            when(usersRepository.save(orphan)).thenReturn(orphan);

            userService.updateUserPartial(uid(6), null, "MANAGER", null, null);
            assertEquals("MANAGER", orphan.getRole().getRole());
            verify(auditLogService).save(eq("ROLE_CHANGED"), eq("User"), eq(uid(6)), eq("boss"), isNull(), any());
        }

        @Test
        @DisplayName("A new password, set by anyone, ends every session of that user")
        void newPasswordEndsSessions() {
            Users user = Users.builder().id(uid(1)).username("alice").passwordHash("old").build();
            when(passwordEncoder.encode("NewPassword2")).thenReturn("new-hash");

            userService.updatePassword(user, "NewPassword2");

            assertEquals("new-hash", user.getPasswordHash());
            verify(sessionRevocationService).credentialsChanged(user);
        }

        @Test
        @DisplayName("A reset through the emailed link also lifts the login lock")
        void resetLiftsTheLock() {
            Users user = Users.builder().id(uid(1)).username("alice").passwordHash("old")
                    .failedLoginAttempts(5).lockedUntil(java.time.LocalDateTime.now().plusMinutes(10)).build();
            when(passwordEncoder.encode("NewPassword2")).thenReturn("new-hash");

            userService.resetPassword(user, "NewPassword2");

            assertEquals(0, user.getFailedLoginAttempts());
            org.junit.jupiter.api.Assertions.assertNull(user.getLockedUntil());
            verify(sessionRevocationService).credentialsChanged(user);
            verify(auditLogService).saveAboutUser("PASSWORD_RESET", user, "via emailed link");
        }

        @Test
        @DisplayName("Create user without a password is refused before anything is saved")
        void shouldRefuseCreateWithoutPassword() {
            UserDTO dto = new UserDTO(null, "newuser1", null, null, uid(3), null, null);
            when(usersRepository.existsByUsername("newuser1")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(Users.builder().username("newuser1").build());

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> userService.createUser(dto));

            assertEquals("Password obbligatoria", ex.getMessage());
            verify(usersRepository, never()).save(any(Users.class));
        }

        /**
         * Test: Delete a user by ID. Verifies repository delete method is
         * called.
         */
        @Test
        @Order(6)
        @DisplayName("Delete user by ID")
        void shouldDeleteUser() {
            Users user = Users.builder().id(uid(1)).username("admin").build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));

            userService.deleteUser(uid(1));

            verify(usersRepository).delete(user);
        }

        /**
         * Test: Throw UserNotFoundException when deleting a missing user.
         */
        @Test
        @Order(60)
        @DisplayName("Delete user throws if not found")
        void shouldThrowWhenDeletingMissingUser() {
            when(usersRepository.findByIdAndOrganizationId(uid(999), TENANT)).thenReturn(Optional.empty());

            UUID id999 = uid(999);
            UserNotFoundException ex = assertThrows(UserNotFoundException.class,
                    () -> userService.deleteUser(id999));

            assertEquals("Utente ID " + uid(999) + " non trovato", ex.getMessage());
            verify(usersRepository, never()).delete(any(Users.class));
        }

        /**
         * Test: Retrieve the currently authenticated user's profile. Simulates
         * security context and validates role and verification flag.
         */
        @Test
        @Order(7)
        @DisplayName("Get current user profile")
        void shouldReturnCurrentUserProfile() {
            Organization organization = Organization.builder().id(uid(1)).name("Acme").build();
            Users user = Users.builder()
                    .id(uid(1))
                    .username("admin")
                    .role(Roles.builder().role("ADMIN").build())
                    .verified(true)
                    .organization(organization)
                    .build();

            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("admin", null, List.of())
            );

            when(usersRepository.findByUsername("admin")).thenReturn(Optional.of(user));

            UserProfileDTO result = userService.getCurrentUserProfile();

            assertEquals("admin", result.username());
            assertEquals("ADMIN", result.role());
            assertTrue(result.verified());
            assertEquals("Acme", result.organizationName());
            assertNull(result.firstName(), "no manager profile: no name to greet with");
        }

        @Test
        @DisplayName("Get current user profile: first name from the manager profile")
        void shouldReturnFirstNameFromManagerProfile() {
            Users user = Users.builder()
                    .id(uid(1))
                    .username("demo")
                    .role(Roles.builder().role("MANAGER").build())
                    .manager(Managers.builder().id(uid(4)).firstName("Marco").lastName("Bellini").build())
                    .build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("demo", null, List.of()));
            when(usersRepository.findByUsername("demo")).thenReturn(Optional.of(user));

            assertEquals("Marco", userService.getCurrentUserProfile().firstName());
            assertEquals("Bellini", userService.getCurrentUserProfile().lastName());
            assertFalse(userService.getCurrentUserProfile().demoAccount(), "no demo account configured");

            org.springframework.test.util.ReflectionTestUtils.setField(userService, "demoLockedUsername", "demo");
            assertTrue(userService.getCurrentUserProfile().demoAccount());
        }

        @Test
        @DisplayName("Change own password: checks the current one, then stores the new hash")
        void shouldChangeOwnPasswordAfterCheckingCurrentOne() {
            Users user = Users.builder().id(uid(1)).username("marco").passwordHash("old-hash").build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("marco", null, List.of()));
            when(usersRepository.findByUsername("marco")).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("OldPass#2026", "old-hash")).thenReturn(true);
            when(passwordEncoder.encode("NewPass#2026")).thenReturn("new-hash");

            userService.changeOwnPassword("OldPass#2026", "NewPass#2026");

            assertEquals("new-hash", user.getPasswordHash());
            verify(usersRepository).save(user);
            verify(auditLogService).saveAboutUser("PASSWORD_CHANGED", user, null);
        }

        @Test
        @DisplayName("Change own password: an account that no longer exists is reported, not created")
        void shouldRefuseOwnPasswordChangeForMissingUser() {
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("ghost", null, List.of()));
            when(usersRepository.findByUsername("ghost")).thenReturn(Optional.empty());

            assertThrows(UsernameNotFoundException.class, () -> userService.changeOwnPassword("a", "NewPass#2026"));
            verify(usersRepository, never()).save(any());
        }

        @Test
        @DisplayName("Get current user profile: a blank demo setting locks nobody")
        void blankDemoSettingIsNoDemo() {
            Users user = Users.builder().id(uid(1)).username("demo").role(Roles.builder().role("MANAGER").build()).build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("demo", null, List.of()));
            when(usersRepository.findByUsername("demo")).thenReturn(Optional.of(user));
            org.springframework.test.util.ReflectionTestUtils.setField(userService, "demoLockedUsername", "   ");

            assertFalse(userService.getCurrentUserProfile().demoAccount());

            org.springframework.test.util.ReflectionTestUtils.setField(userService, "demoLockedUsername", "showroom");
            assertFalse(userService.getCurrentUserProfile().demoAccount(), "another account is the demo one");
        }

        @Test
        @DisplayName("Get current user profile: the demo's administrator, who only looks, is a demo account too")
        void readOnlyDemoAdministratorIsADemoAccount() {
            Users user = Users.builder().id(uid(1)).username("demo-admin").role(Roles.builder().role("ADMIN").build()).build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("demo-admin", null, List.of()));
            when(usersRepository.findByUsername("demo-admin")).thenReturn(Optional.of(user));
            org.springframework.test.util.ReflectionTestUtils.setField(userService, "demoLockedUsername", "demo");
            assertFalse(userService.getCurrentUserProfile().demoAccount(), "only the responsabile configured");

            org.springframework.test.util.ReflectionTestUtils.setField(userService, "demoReadOnlyUsername", "demo-admin");
            assertTrue(userService.getCurrentUserProfile().demoAccount());
        }

        @Test
        @DisplayName("Change own password: a wrong current password changes nothing")
        void shouldRefuseOwnPasswordChangeWithWrongCurrentOne() {
            Users user = Users.builder().id(uid(1)).username("marco").passwordHash("old-hash").build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("marco", null, List.of()));
            when(usersRepository.findByUsername("marco")).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("wrong", "old-hash")).thenReturn(false);

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.changeOwnPassword("wrong", "NewPass#2026"));

            assertEquals("La password attuale non è corretta", ex.getMessage());
            assertEquals("old-hash", user.getPasswordHash());
            verify(usersRepository, never()).save(any());
        }

        /**
         * Tests findByEmail() across all scenarios: found, not found, null manager, null email.
         */
        @ParameterizedTest(name = "{0}")
        @MethodSource("findByEmailCases")
        @Order(8)
        void findByEmail(String description, String email, List<Users> repoResponse, boolean expectedPresent) {
            when(usersRepository.findAllByManagerEmailIgnoreCase(email)).thenReturn(repoResponse);

            List<Users> result = userService.findAllByEmail(email);

            assertEquals(expectedPresent, !result.isEmpty());
            if (expectedPresent) {
                assertEquals("managerUser", result.get(0).getUsername());
            }
        }

        static Stream<Arguments> findByEmailCases() {
            Users found = Users.builder()
                    .id(uid(1))
                    .username("managerUser")
                    .manager(Managers.builder().email("found@example.com").build())
                    .build();
            return Stream.of(
                    Arguments.of("found by manager email", "found@example.com", List.of(found), true),
                    Arguments.of("email not found returns empty", "notfound@example.com", List.of(), false),
                    Arguments.of("manager is null returns empty", "email@example.com", List.of(), false),
                    Arguments.of("manager email is null returns empty", "email@example.com", List.of(), false)
            );
        }

        /**
         * Test: Update a user's password and persist the change. Verifies
         * password encoding and repository save.
         */
        @Test
        @Order(9)
        @DisplayName("Update user password")
        void shouldUpdateUserPassword() {
            Users user = Users.builder()
                    .id(uid(1))
                    .username("user")
                    .build();

            when(passwordEncoder.encode("newSecret")).thenReturn("encodedSecret");

            userService.updatePassword(user, "newSecret");

            assertEquals("encodedSecret", user.getPasswordHash());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Throw exception when trying to register with an existing
         * username.
         */
        @Test
        @Order(10)
        @DisplayName("Register user fails if username exists")
        void shouldThrowIfUsernameExists() {
            UserDTO dto = new UserDTO(null, "existingUser", "password1", null, null, null, null);
            when(usersRepository.existsByUsername("existingUser")).thenReturn(true);

            IllegalArgumentException ex
                    = assertThrows(IllegalArgumentException.class, () -> userService.createUser(dto));
            assertEquals("Username già esistente.", ex.getMessage());
        }

        /**
         * Test: Should throw exception if manager ID is already assigned to
         * another user during registration.
         */
        @Test
        @Order(11)
        @DisplayName("Register user fails if manager already assigned")
        void shouldThrowIfManagerAlreadyAssigned() {
            UserDTO dto = new UserDTO(null, "newuser", "password1", uid(1), null, null, null);
            when(usersRepository.existsByUsername("newuser")).thenReturn(false);
            when(usersRepository.existsByManagerId(uid(1))).thenReturn(true);

            IllegalArgumentException ex
                    = assertThrows(IllegalArgumentException.class, () -> userService.createUser(dto));
            assertEquals("Questo manager è già associato a un altro utente.", ex.getMessage());
        }

        /**
         * Test: Should throw exception if manager is not found during user
         * update.
         */
        @Test
        @Order(12)
        @DisplayName("Update user fails if manager not found")
        void shouldThrowIfManagerNotFound() {
            UserDTO dto = new UserDTO(uid(1), "user", "password1", uid(10), uid(1), null, null);
            Users user = Users.builder().id(uid(1)).build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(passwordEncoder.encode("password1")).thenReturn("encoded");
            when(managersRepository.findByIdAndOrganizationId(uid(10), TENANT)).thenReturn(Optional.empty());

            UUID id1 = uid(1);
            IllegalArgumentException ex
                    = assertThrows(IllegalArgumentException.class, () -> userService.updateUser(id1, dto));
            assertEquals("ID manager non trovato", ex.getMessage());
        }

        /**
         * Test: Should throw exception if role is not found during user update.
         */
        @Test
        @Order(13)
        @DisplayName("Update user fails if role not found")
        void shouldThrowIfRoleNotFound() {
            UserDTO dto = new UserDTO(uid(1), "user", "password1", uid(1), uid(20), null, null);
            Users user = Users.builder().id(uid(1)).build();
            Managers manager = Managers.builder().id(uid(1)).build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(passwordEncoder.encode("password1")).thenReturn("encoded");
            when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(manager));
            when(rolesRepository.findById(uid(20))).thenReturn(Optional.empty());

            UUID id1 = uid(1);
            IllegalArgumentException ex
                    = assertThrows(IllegalArgumentException.class, () -> userService.updateUser(id1, dto));
            assertEquals("ID ruolo non trovato", ex.getMessage());
        }

        /**
         * Test: Should throw exception if current authenticated user is not
         * found in the database.
         */
        @Test
        @Order(14)
        @DisplayName("Get current user profile fails if user not found")
        void shouldThrowIfCurrentUserNotFound() {
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("ghost", null, List.of())
            );

            when(usersRepository.findByUsername("ghost")).thenReturn(Optional.empty());

            UsernameNotFoundException ex
                    = assertThrows(UsernameNotFoundException.class, () -> userService.getCurrentUserProfile());
            assertEquals("Utente non trovato: ghost", ex.getMessage());
        }

        /**
         * Test: Save user entity directly using repository.
         */
        @Test
        @Order(15)
        @DisplayName("Save user directly")
        void shouldSaveUserDirectly() {
            Users user = Users.builder().username("saveuser").build();
            userService.save(user);
            verify(usersRepository).save(user);
        }

        /**
         * Test: Successfully register user when manager ID is provided and not
         * yet assigned.
         */
        @Test
        @Order(17)
        @DisplayName("Register user passes if managerId is not null and not assigned")
        void shouldRegisterUserIfManagerIdNotAssigned() {
            UserDTO dto = new UserDTO(null, "newUser", "password", uid(1), uid(2), null, null);
            Users user = Users.builder().username("newUser").build();
            Users saved = Users.builder().id(uid(1)).username("newUser").build();
            UserDTO savedDTO = new UserDTO(uid(1), "newUser", null, uid(1), uid(2), null, null);

            when(usersRepository.existsByUsername("newUser")).thenReturn(false);
            when(usersRepository.existsByManagerId(uid(1))).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("password")).thenReturn("encodedPassword");
            when(usersRepository.save(user)).thenReturn(saved);
            when(userMapper.toDTO(saved)).thenReturn(savedDTO);

            UserDTO result = userService.createUser(dto);

            assertEquals("newUser", result.username());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Successfully register user when manager ID is null.
         */
        @Test
        @Order(20)
        @DisplayName("Register user when managerId is null")
        void shouldRegisterUserIfManagerIdIsNull() {
            UserDTO dto = new UserDTO(null, "userNoManager", "password1", null, uid(2), null, null);
            Users user = Users.builder().username("userNoManager").build();
            Users saved = Users.builder().id(uid(1)).username("userNoManager").build();
            UserDTO savedDTO = new UserDTO(uid(1), "userNoManager", null, null, uid(2), null, null);

            when(usersRepository.existsByUsername("userNoManager")).thenReturn(false);
            when(userMapper.toEntity(dto)).thenReturn(user);
            when(passwordEncoder.encode("password1")).thenReturn("encodedPass");
            when(usersRepository.save(user)).thenReturn(saved);
            when(userMapper.toDTO(saved)).thenReturn(savedDTO);

            UserDTO result = userService.createUser(dto);

            assertEquals("userNoManager", result.username());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Should throw UserNotFoundException with correct message when
         * user ID does not exist.
         */
        @Test
        @Order(21)
        @DisplayName("Get user by ID throws with correct message")
        void shouldThrowUserNotFoundWithCorrectMessage() {
            UUID userId = uid(123);
            when(usersRepository.findByIdAndOrganizationId(userId, TENANT)).thenReturn(Optional.empty());

            UserNotFoundException ex = assertThrows(UserNotFoundException.class, () -> userService.getUserById(userId));
            assertEquals("Utente ID " + uid(123) + " non trovato", ex.getMessage());
        }

        /**
         * Test: Should throw UserNotFoundException with correct message during
         * update when user ID is not found.
         */
        @Test
        @Order(22)
        @DisplayName("Update user throws with correct UserNotFoundException message")
        void shouldThrowUserNotFoundWithCorrectMessageInUpdate() {
            UUID userId = uid(999);
            UserDTO dto = new UserDTO(userId, "updatedUser", "password1", uid(1), uid(1), null, null);

            when(usersRepository.findByIdAndOrganizationId(userId, TENANT)).thenReturn(Optional.empty());

            UserNotFoundException exception = assertThrows(UserNotFoundException.class, () -> userService.updateUser(userId, dto));

            assertEquals("Utente ID " + uid(999) + " non trovato", exception.getMessage());
        }

        /**
         * Test: Successfully invite a user with MANAGER role and generate
         * invite link.
         */
        @Test
        @Order(23)
        @DisplayName("Invite user successfully generates token and link")
        void shouldInviteUserSuccessfully() {
            Managers manager = Managers.builder().id(uid(1)).email("manager@company.com").build();

            when(usersRepository.existsByUsername("newmanager")).thenReturn(false);
            when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(manager));

            UserService.InviteResult invite = userService.inviteUser("newmanager", "MANAGER", uid(1));
            String result = invite.inviteLink();

            assertTrue(result.contains("/complete-invite?token="));
            // The invitation really leaves by email, to the address the admin typed.
            verify(emailService).sendInviteEmail(org.mockito.ArgumentMatchers.eq("newmanager"),
                    org.mockito.ArgumentMatchers.eq(result), any(), any(), org.mockito.ArgumentMatchers.eq(24));
            assertTrue(invite.emailSent());
            // No admin with an email in this organization: nobody to tell, and no failure.
            verify(emailService, never()).sendEmail(any(), any(), any());
            org.mockito.ArgumentCaptor<InviteToken> saved = org.mockito.ArgumentCaptor.forClass(InviteToken.class);
            verify(inviteTokenRepository).save(saved.capture());
            // The link carries the token, the database only its hash (OWASP API2).
            String token = result.substring(result.indexOf("token=") + "token=".length());
            assertEquals(TokenHash.sha256Hex(token), saved.getValue().getToken());
            // Who was invited is recorded, the link never.
            ArgumentCaptor<String> details = ArgumentCaptor.forClass(String.class);
            verify(auditLogService).save(org.mockito.ArgumentMatchers.eq("USER_INVITED"),
                    org.mockito.ArgumentMatchers.eq("Manager"), org.mockito.ArgumentMatchers.eq(uid(1)),
                    any(), org.mockito.ArgumentMatchers.eq(TENANT), details.capture());
            assertEquals("username=newmanager role=MANAGER", details.getValue());
            assertFalse(details.getValue().contains(token));
        }

        @Test
        @DisplayName("Should keep the invitation, and hand the link to the admin, when the email cannot be sent")
        void shouldKeepTheInviteWhenTheEmailFails() {
            Managers manager = Managers.builder().id(uid(1)).email("manager@company.com").build();
            when(usersRepository.existsByUsername("giorgio@example.com")).thenReturn(false);
            when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(manager));
            doThrow(new com.donatodev.bcm_backend.exception.EmailSendingException("down", null))
                    .when(emailService).sendInviteEmail(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());

            Users admin = new Users();
            admin.setManager(Managers.builder().email("boss@acme.example").build());
            when(usersRepository.findByOrganizationIdAndRoleRole(TENANT, "ADMIN")).thenReturn(List.of(admin));

            UserService.InviteResult invite = userService.inviteUser("giorgio@example.com", "MANAGER", uid(1));

            assertFalse(invite.emailSent());
            // The admins hear of the invitation anyway: an intruder's one would not go unnoticed.
            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendEmail(org.mockito.ArgumentMatchers.eq("boss@acme.example"),
                    org.mockito.ArgumentMatchers.eq("BCM: invito inviato a giorgio@example.com"), body.capture());
            // The profile has no name here: the email stands for the person. No alarm words (spam filters).
            assertTrue(body.getValue().contains("<strong>giorgio@example.com</strong>"));
            assertFalse(body.getValue().contains("cambia subito la password"));
            assertTrue(invite.inviteLink().contains("/complete-invite?token="));
            verify(inviteTokenRepository).save(any());
        }

        @Test
        @DisplayName("The invitation names the inviter by first and last name, and no period doubles after S.r.l.")
        void inviteNamesThePersonNotTheAccount() {
            Organization organization = Organization.builder().id(TENANT).name("Officine Prova S.r.l.").build();
            Managers manager = Managers.builder().id(uid(1)).firstName("Marco").lastName("Verdi")
                    .email("marco@prova.example").organization(organization).build();
            when(usersRepository.existsByUsername("marco@prova.example")).thenReturn(false);
            when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(manager));
            Users giulia = Users.builder().username("giulia")
                    .manager(Managers.builder().firstName("Giulia").lastName("Bianchi").email("giulia@prova.example").build()).build();
            when(usersRepository.findByUsername("giulia")).thenReturn(Optional.of(giulia));
            when(usersRepository.findByOrganizationIdAndRoleRole(TENANT, "ADMIN")).thenReturn(List.of(giulia));
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("giulia", null, List.of()));

            userService.inviteUser("marco@prova.example", "MANAGER", uid(1));

            verify(emailService).sendInviteEmail(eq("marco@prova.example"), any(), eq("Officine Prova S.r.l."),
                    eq("Giulia Bianchi"), org.mockito.ArgumentMatchers.anyInt());
            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendEmail(eq("giulia@prova.example"), any(), body.capture());
            assertTrue(body.getValue().contains("<strong>Giulia Bianchi</strong> ha invitato"));
            assertTrue(body.getValue().contains("S.r.l.</strong> in BCM."));
            // The account name still goes to the audit log, where the account is what counts.
            verify(auditLogService).save(eq("USER_INVITED"), eq("Manager"), eq(uid(1)), eq("giulia"), eq(TENANT), any());
        }

        @Test
        @DisplayName("Without a name on the inviter's profile the invitation falls back to the username")
        void inviteFallsBackToTheUsername() {
            Managers manager = Managers.builder().id(uid(1)).email("manager@company.com").build();
            when(usersRepository.existsByUsername("newmanager")).thenReturn(false);
            when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(manager));
            when(usersRepository.findByUsername("root")).thenReturn(
                    Optional.of(Users.builder().username("root").manager(Managers.builder().build()).build()));
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated("root", null, List.of()));

            userService.inviteUser("newmanager", "MANAGER", uid(1));

            verify(emailService).sendInviteEmail(eq("newmanager"), any(), any(), eq("root"), org.mockito.ArgumentMatchers.anyInt());
        }

        @Test
        @DisplayName("The admins' notice skips an admin without email, and one failing never stops the others or the invite")
        void adminNoticeSurvivesMissingAndFailingEmails() {
            Managers manager = Managers.builder().id(uid(1)).email("manager@company.com").build();
            when(usersRepository.existsByUsername("giorgio@example.com")).thenReturn(false);
            when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(manager));
            Users noProfile = new Users();
            Users blank = new Users();
            blank.setManager(Managers.builder().email(" ").build());
            Users failing = new Users();
            failing.setManager(Managers.builder().email("down@acme.example").build());
            Users reached = new Users();
            reached.setManager(Managers.builder().email("boss@acme.example").build());
            when(usersRepository.findByOrganizationIdAndRoleRole(TENANT, "ADMIN"))
                    .thenReturn(List.of(noProfile, blank, failing, reached));
            doThrow(new IllegalStateException("smtp down")).when(emailService)
                    .sendEmail(org.mockito.ArgumentMatchers.eq("down@acme.example"), any(), any());

            UserService.InviteResult invite = userService.inviteUser("giorgio@example.com", "MANAGER", uid(1));

            assertTrue(invite.inviteLink().contains("/complete-invite?token="));
            verify(emailService).sendEmail(org.mockito.ArgumentMatchers.eq("boss@acme.example"), any(), any());
            verify(emailService, times(2)).sendEmail(any(), any(), any());
        }

        /**
         * Test: Should throw exception if username already exists during
         * invite.
         */
        @Test
        @Order(24)
        @DisplayName("Invite user fails if username already exists")
        void shouldThrowIfUsernameExistsDuringInvite() {
            when(usersRepository.existsByUsername("existinguser")).thenReturn(true);

            UUID id1 = uid(1);
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> userService.inviteUser("existinguser", "MANAGER", id1));
            assertEquals("Username già esistente.", ex.getMessage());
        }

        /**
         * Test: Should throw exception if role is not MANAGER during invite.
         */
        @Test
        @Order(25)
        @DisplayName("Invite user fails if role is not MANAGER")
        void shouldThrowIfRoleNotManagerDuringInvite() {
            when(usersRepository.existsByUsername("user")).thenReturn(false);

            UUID id1 = uid(1);
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> userService.inviteUser("user", "USER", id1));

            assertEquals("Solo il ruolo MANAGER è consentito tramite invito.", ex.getMessage());

        }

        /**
         * Test: Should throw exception if manager is not found during invite.
         */
        @Test
        @Order(26)
        @DisplayName("Invite user fails if manager not found")
        void shouldThrowIfManagerNotFoundDuringInvite() {
            when(usersRepository.existsByUsername("user")).thenReturn(false);
            when(managersRepository.findByIdAndOrganizationId(uid(999), TENANT)).thenReturn(Optional.empty());

            UUID id999 = uid(999);
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> userService.inviteUser("user", "MANAGER", id999));

            assertEquals("Manager non trovato", ex.getMessage());
        }

        /**
         * Test: Successfully complete invite and create new user.
         */
        @Test
        @Order(27)
        @DisplayName("Complete invite successfully creates new user")
        void shouldCompleteInviteSuccessfully() {
            String token = "valid-token-123";
            Organization organization = Organization.builder().id(uid(9)).name("Acme").build();
            Managers manager = Managers.builder().id(uid(1)).email("mgr@company.com").organization(organization).build();
            Roles role = Roles.builder().role("MANAGER").build();

            InviteToken inviteToken = InviteToken.builder()
                    .token(token)
                    .username("inviteduser")
                    .role("MANAGER")
                    .managerId(uid(1))
                    .expiryDate(LocalDateTime.of(2027, Month.JUNE, 16, 12, 0))
                    .used(false)
                    .build();

            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex(token))).thenReturn(Optional.of(inviteToken));
            when(usersRepository.existsByUsername("inviteduser")).thenReturn(false);
            when(usersRepository.existsByManagerId(uid(1))).thenReturn(false);
            when(managersRepository.findById(uid(1))).thenReturn(Optional.of(manager));
            when(rolesRepository.findByRole("MANAGER")).thenReturn(Optional.of(role));
            when(passwordEncoder.encode("mypassword")).thenReturn("encodedpass");

            userService.completeInvite(token, "mypassword");

            ArgumentCaptor<Users> userCaptor = ArgumentCaptor.forClass(Users.class);
            verify(usersRepository).save(userCaptor.capture());
            assertEquals(organization, userCaptor.getValue().getOrganization());
            verify(inviteTokenRepository).save(any(InviteToken.class));
            assertTrue(inviteToken.isUsed());
            verify(auditLogService).saveAboutUser("INVITE_ACCEPTED", userCaptor.getValue(), "role=MANAGER");
        }

        @Test
        @DisplayName("Tells every admin with an email that the invitation was accepted")
        void shouldTellTheAdminsWhenAnInviteIsAccepted() {
            String token = "valid-token-456";
            Organization organization = Organization.builder().id(uid(9)).name("Acme & Co").build();
            Managers manager = Managers.builder().id(uid(1)).email("mgr@company.com").organization(organization).build();
            Users admin = new Users();
            admin.setManager(Managers.builder().email("boss@acme.example").build());
            Users adminWithoutEmail = new Users();
            InviteToken inviteToken = InviteToken.builder().token(token).username("giorgio@acme.example").role("MANAGER")
                    .managerId(uid(1)).expiryDate(LocalDateTime.of(2027, Month.JUNE, 16, 12, 0)).used(false).build();
            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex(token))).thenReturn(Optional.of(inviteToken));
            when(managersRepository.findById(uid(1))).thenReturn(Optional.of(manager));
            when(rolesRepository.findByRole("MANAGER")).thenReturn(Optional.of(Roles.builder().role("MANAGER").build()));
            when(passwordEncoder.encode(any())).thenReturn("encodedpass");
            when(usersRepository.findByOrganizationIdAndRoleRole(uid(9), "ADMIN")).thenReturn(List.of(admin, adminWithoutEmail));

            userService.completeInvite(token, "mypassword");

            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendEmail(org.mockito.ArgumentMatchers.eq("boss@acme.example"),
                    org.mockito.ArgumentMatchers.eq("Acme & Co: giorgio@acme.example è entrato in BCM"), body.capture());
            assertTrue(body.getValue().contains("<strong>giorgio@acme.example</strong>"));
            assertFalse(body.getValue().contains("eliminalo"));
            assertTrue(body.getValue().contains("Acme &amp; Co"));
            verify(emailService, times(1)).sendEmail(any(), any(), any());
        }

        /**
         * Test: Should throw exception if invite token is invalid.
         */
        @Test
        @Order(28)
        @DisplayName("Complete invite fails if token is invalid")
        void shouldThrowIfInviteTokenInvalid() {
            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex("invalid"))).thenReturn(Optional.empty());

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> userService.completeInvite("invalid", "password"));

            assertEquals("Token di invito non valido", ex.getMessage());
        }

        /**
         * Test: Should throw exception if invite token is already used.
         */
        @Test
        @Order(29)
        @DisplayName("Complete invite fails if token already used")
        void shouldThrowIfInviteTokenAlreadyUsed() {
            InviteToken usedToken = InviteToken.builder()
                    .token("used-token")
                    .username("user")
                    .used(true)
                    .expiryDate(LocalDateTime.of(2027, Month.JUNE, 16, 12, 0))
                    .build();

            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex("used-token"))).thenReturn(Optional.of(usedToken));

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.completeInvite("used-token", "password"));

            assertEquals("Token di invito già usato o scaduto", ex.getMessage());
        }

        /**
         * Test: Should throw exception if invite token is expired.
         */
        @Test
        @Order(30)
        @DisplayName("Complete invite fails if token expired")
        void shouldThrowIfInviteTokenExpired() {
            InviteToken expiredToken = InviteToken.builder()
                    .token("expired-token")
                    .username("user")
                    .used(false)
                    .expiryDate(LocalDateTime.of(2020, Month.JANUARY, 1, 12, 0))
                    .build();

            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex("expired-token"))).thenReturn(Optional.of(expiredToken));

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.completeInvite("expired-token", "password"));

            assertEquals("Token di invito già usato o scaduto", ex.getMessage());
        }

        /**
         * Test: Should throw exception if username already exists during
         * complete invite.
         */
        @Test
        @Order(31)
        @DisplayName("Complete invite fails if username exists")
        void shouldThrowIfUsernameExistsOnCompleteInvite() {
            InviteToken inviteToken = InviteToken.builder()
                    .token("token")
                    .username("existinguser")
                    .used(false)
                    .expiryDate(LocalDateTime.of(2027, Month.JUNE, 16, 12, 0))
                    .build();

            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex("token"))).thenReturn(Optional.of(inviteToken));
            when(usersRepository.existsByUsername("existinguser")).thenReturn(true);

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.completeInvite("token", "password"));

            assertEquals("Utente già esistente.", ex.getMessage());
        }

        /**
         * Test: Should throw exception if manager already assigned during
         * complete invite.
         */
        @Test
        @Order(32)
        @DisplayName("Complete invite fails if manager already assigned")
        void shouldThrowIfManagerAlreadyAssignedOnCompleteInvite() {
            InviteToken inviteToken = InviteToken.builder()
                    .token("token")
                    .username("newuser")
                    .managerId(uid(1))
                    .used(false)
                    .expiryDate(LocalDateTime.of(2027, Month.JUNE, 16, 12, 0))
                    .build();

            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex("token"))).thenReturn(Optional.of(inviteToken));
            when(usersRepository.existsByUsername("newuser")).thenReturn(false);
            when(usersRepository.existsByManagerId(uid(1))).thenReturn(true);

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.completeInvite("token", "password"));

            assertEquals("Questo manager è già associato a un altro utente.", ex.getMessage());
        }

        /**
         * Test: Update user partial - update only username successfully.
         */
        @Test
        @Order(33)
        @DisplayName("Update user partial - update username only")
        void shouldUpdateUsernameOnlyInPartialUpdate() {
            Users user = Users.builder()
                    .id(uid(1))
                    .username("oldusername")
                    .passwordHash("oldpass")
                    .build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.existsByUsername("newusername")).thenReturn(false);
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), "newusername", null, null, null);

            assertEquals("newusername", result.getUsername());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Update user partial - fails if new username already exists.
         */
        @Test
        @Order(34)
        @DisplayName("Update user partial - fails if username exists")
        void shouldThrowIfUsernameExistsInPartialUpdate() {
            Users user = Users.builder()
                    .id(uid(1))
                    .username("olduser")
                    .build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.existsByUsername("existinguser")).thenReturn(true);

            UUID id1 = uid(1);
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.updateUserPartial(id1, "existinguser", null, null, null));

            assertEquals("Username già esistente.", ex.getMessage());
        }

        /**
         * Test: Update user partial - skip username update if same as current.
         */
        @Test
        @Order(35)
        @DisplayName("Update user partial - skip if username unchanged")
        void shouldSkipUsernameUpdateIfUnchanged() {
            Users user = Users.builder()
                    .id(uid(1))
                    .username("sameuser")
                    .build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), "sameuser", null, null, null);

            assertEquals("sameuser", result.getUsername());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Update user partial - update only role successfully.
         */
        @Test
        @Order(36)
        @DisplayName("Update user partial - update role only")
        void shouldUpdateRoleOnlyInPartialUpdate() {
            Users user = Users.builder().id(uid(1)).username("user").build();
            Roles role = Roles.builder().id(uid(2)).role("ADMIN").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(rolesRepository.findByRole("ADMIN")).thenReturn(Optional.of(role));
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), null, "ADMIN", null, null);

            assertEquals(role, result.getRole());
            verify(usersRepository).save(user);
        }

        @Test
        @DisplayName("A change of role is audited by name, from and to")
        void roleChangeIsAudited() {
            Users user = Users.builder().id(uid(1)).username("mrossi")
                    .role(Roles.builder().id(uid(3)).role("MANAGER").build()).build();
            Roles admin = Roles.builder().id(uid(2)).role("ADMIN").build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(rolesRepository.findByRole("ADMIN")).thenReturn(Optional.of(admin));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUserPartial(uid(1), null, "ADMIN", null, null);

            verify(auditLogService).save(org.mockito.ArgumentMatchers.eq("ROLE_CHANGED"),
                    org.mockito.ArgumentMatchers.eq("User"), org.mockito.ArgumentMatchers.eq(uid(1)),
                    org.mockito.ArgumentMatchers.nullable(String.class), org.mockito.ArgumentMatchers.nullable(UUID.class),
                    org.mockito.ArgumentMatchers.eq("user=mrossi role MANAGER -> ADMIN"));
        }

        @Test
        @DisplayName("A change of role through the full update is audited too")
        void roleChangeThroughFullUpdateIsAudited() {
            Users user = Users.builder().id(uid(1)).username("mrossi")
                    .role(Roles.builder().id(uid(3)).role("MANAGER").build()).build();
            Roles admin = Roles.builder().id(uid(2)).role("ADMIN").build();
            Managers manager = Managers.builder().id(uid(4)).build();
            UserDTO dto = new UserDTO(uid(1), "mrossi", null, uid(4), uid(2), null, null);
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(managersRepository.findByIdAndOrganizationId(uid(4), TENANT)).thenReturn(Optional.of(manager));
            when(rolesRepository.findById(uid(2))).thenReturn(Optional.of(admin));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUser(uid(1), dto);

            verify(auditLogService).save(org.mockito.ArgumentMatchers.eq("ROLE_CHANGED"),
                    org.mockito.ArgumentMatchers.eq("User"), org.mockito.ArgumentMatchers.eq(uid(1)),
                    org.mockito.ArgumentMatchers.nullable(String.class), org.mockito.ArgumentMatchers.nullable(UUID.class),
                    org.mockito.ArgumentMatchers.eq("user=mrossi role MANAGER -> ADMIN"));
        }

        @Test
        @DisplayName("The same role again, or no role in the request, records no change of role")
        void sameRoleIsNotAudited() {
            Roles manager = Roles.builder().id(uid(3)).role("MANAGER").build();
            Users user = Users.builder().id(uid(1)).username("mrossi").role(manager).build();
            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(rolesRepository.findByRole("MANAGER")).thenReturn(Optional.of(manager));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUserPartial(uid(1), null, "MANAGER", null, null);
            userService.updateUserPartial(uid(1), "mrossi2", null, null, null);

            verify(auditLogService, never()).save(org.mockito.ArgumentMatchers.eq("ROLE_CHANGED"), any(), any(), any(),
                    any(), any());
        }

        /**
         * Test: Update user partial - fails if role not found.
         */
        @Test
        @Order(37)
        @DisplayName("Update user partial - fails if role not found")
        void shouldThrowIfRoleNotFoundInPartialUpdate() {
            Users user = Users.builder().id(uid(1)).username("user").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(rolesRepository.findByRole("INVALIDROLE")).thenReturn(Optional.empty());

            UUID id1 = uid(1);
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.updateUserPartial(id1, null, "INVALIDROLE", null, null));

            assertEquals("Ruolo non trovato: INVALIDROLE", ex.getMessage());
        }

        /**
         * Test: Update user partial - update only manager successfully.
         */
        @Test
        @Order(38)
        @DisplayName("Update user partial - update manager only")
        void shouldUpdateManagerOnlyInPartialUpdate() {
            Users user = Users.builder().id(uid(1)).username("user").build();
            Managers manager = Managers.builder().id(uid(5)).build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(managersRepository.findByIdAndOrganizationId(uid(5), TENANT)).thenReturn(Optional.of(manager));
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), null, null, uid(5), null);

            assertEquals(manager, result.getManager());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Update user partial - fails if manager not found.
         */
        @Test
        @Order(39)
        @DisplayName("Update user partial - fails if manager not found")
        void shouldThrowIfManagerNotFoundInPartialUpdate() {
            Users user = Users.builder().id(uid(1)).username("user").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(managersRepository.findByIdAndOrganizationId(uid(999), TENANT)).thenReturn(Optional.empty());

            UUID id1 = uid(1);
            UUID id999 = uid(999);
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.updateUserPartial(id1, null, null, id999, null));

            assertEquals("ID manager non trovato", ex.getMessage());
        }

        /**
         * Test: Update user partial - update only password successfully.
         */
        @Test
        @Order(40)
        @DisplayName("Update user partial - update password only")
        void shouldUpdatePasswordOnlyInPartialUpdate() {
            Users user = Users.builder().id(uid(1)).username("user").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(passwordEncoder.encode("newpassword")).thenReturn("encodednewpass");
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), null, null, null, "newpassword");

            assertEquals("encodednewpass", result.getPasswordHash());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Update user partial - user not found throws exception.
         */
        @Test
        @Order(41)
        @DisplayName("Update user partial - fails if user not found")
        void shouldThrowIfUserNotFoundInPartialUpdate() {
            when(usersRepository.findByIdAndOrganizationId(uid(999), TENANT)).thenReturn(Optional.empty());

            UUID id999 = uid(999);
            UserNotFoundException ex = assertThrows(UserNotFoundException.class,
                    () -> userService.updateUserPartial(id999, "newname", null, null, null));

            assertEquals("Utente ID " + uid(999) + " non trovato", ex.getMessage());
        }

        /**
         * Test: Update user partial - skip username if null.
         */
        @Test
        @Order(42)
        @DisplayName("Update user partial - skip username if null")
        void shouldSkipUsernameIfNull() {
            Users user = Users.builder().id(uid(1)).username("original").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), null, null, null, null);

            assertEquals("original", result.getUsername());
        }

        /**
         * Test: Update user partial - skip username if blank.
         */
        @Test
        @Order(43)
        @DisplayName("Update user partial - skip username if blank")
        void shouldSkipUsernameIfBlank() {
            Users user = Users.builder().id(uid(1)).username("original").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), "   ", null, null, null);

            assertEquals("original", result.getUsername());
        }

        /**
         * Test: Update user partial - skip role if blank.
         */
        @Test
        @Order(44)
        @DisplayName("Update user partial - skip role if blank")
        void shouldSkipRoleIfBlank() {
            Users user = Users.builder().id(uid(1)).username("user").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUserPartial(uid(1), null, "  ", null, null);

            verify(rolesRepository, never()).findByRole(any());
        }

        /**
         * Test: Update user partial - skip password if blank.
         */
        @Test
        @Order(45)
        @DisplayName("Update user partial - skip password if blank")
        void shouldSkipPasswordIfBlank() {
            Users user = Users.builder().id(uid(1)).username("user").build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.save(user)).thenReturn(user);

            userService.updateUserPartial(uid(1), null, null, null, "   ");

            verify(passwordEncoder, never()).encode(any());
        }

        /**
         * Test: Update user partial - update all fields at once.
         */
        @Test
        @Order(46)
        @DisplayName("Update user partial - update all fields")
        void shouldUpdateAllFieldsInPartialUpdate() {
            Users user = Users.builder().id(uid(1)).username("olduser").build();
            Roles role = Roles.builder().id(uid(2)).role("MANAGER").build();
            Managers manager = Managers.builder().id(uid(3)).build();

            when(usersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(user));
            when(usersRepository.existsByUsername("newuser")).thenReturn(false);
            when(rolesRepository.findByRole("MANAGER")).thenReturn(Optional.of(role));
            when(managersRepository.findByIdAndOrganizationId(uid(3), TENANT)).thenReturn(Optional.of(manager));
            when(passwordEncoder.encode("newpass12")).thenReturn("encodedpass");
            when(usersRepository.save(user)).thenReturn(user);

            Users result = userService.updateUserPartial(uid(1), "newuser", "MANAGER", uid(3), "newpass12");

            assertEquals("newuser", result.getUsername());
            assertEquals(role, result.getRole());
            assertEquals(manager, result.getManager());
            assertEquals("encodedpass", result.getPasswordHash());
            verify(usersRepository).save(user);
        }

        /**
         * Test: Should throw exception if manager not found during complete
         * invite.
         */
        @Test
        @Order(58)
        @DisplayName("Complete invite fails if manager not found")
        void shouldThrowIfManagerNotFoundOnCompleteInvite() {
            String token = "valid-token";
            InviteToken inviteToken = InviteToken.builder()
                    .token(token)
                    .username("newuser")
                    .role("MANAGER")
                    .managerId(uid(999))
                    .expiryDate(LocalDateTime.of(2027, Month.JUNE, 16, 12, 0))
                    .used(false)
                    .build();

            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex(token))).thenReturn(Optional.of(inviteToken));
            when(usersRepository.existsByUsername("newuser")).thenReturn(false);
            when(usersRepository.existsByManagerId(uid(999))).thenReturn(false);
            when(managersRepository.findById(uid(999))).thenReturn(Optional.empty());

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.completeInvite(token, "password"));

            assertEquals("Manager non trovato", ex.getMessage());
            verify(usersRepository, never()).save(any(Users.class));
        }

        /**
         * Test: Should throw exception if role not found during complete
         * invite.
         */
        @Test
        @Order(59)
        @DisplayName("Complete invite fails if role not found")
        void shouldThrowIfRoleNotFoundOnCompleteInvite() {
            String token = "valid-token";
            Managers manager = Managers.builder().id(uid(1)).email("mgr@company.com").build();

            InviteToken inviteToken = InviteToken.builder()
                    .token(token)
                    .username("newuser")
                    .role("INVALIDROLE")
                    .managerId(uid(1))
                    .expiryDate(LocalDateTime.of(2027, Month.JUNE, 16, 12, 0))
                    .used(false)
                    .build();

            when(inviteTokenRepository.findByToken(TokenHash.sha256Hex(token))).thenReturn(Optional.of(inviteToken));
            when(usersRepository.existsByUsername("newuser")).thenReturn(false);
            when(usersRepository.existsByManagerId(uid(1))).thenReturn(false);
            when(managersRepository.findById(uid(1))).thenReturn(Optional.of(manager));
            when(rolesRepository.findByRole("INVALIDROLE")).thenReturn(Optional.empty());

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> userService.completeInvite(token, "password"));

            assertEquals("Ruolo non trovato: INVALIDROLE", ex.getMessage());
            verify(usersRepository, never()).save(any(Users.class));
        }

        /**
         * Test: getAllUsers with TenantContext uses org-filtered repository.
         */
        @Test
        @Order(61)
        @DisplayName("Get all users with TenantContext uses org-filtered repository")
        void shouldGetAllUsersWithTenantContext() {
            Users user = Users.builder().id(uid(1)).username("orguser").build();
            UserDTO dto = new UserDTO(uid(1), "orguser", "password1", uid(1), uid(1), null, null);

            TenantContext.set(uid(2));
            try {
                when(usersRepository.findAllByOrganizationId(uid(2))).thenReturn(List.of(user));
                when(userMapper.toDTO(user)).thenReturn(dto);

                List<UserDTO> result = userService.getAllUsers();

                assertEquals(1, result.size());
                verify(usersRepository).findAllByOrganizationId(uid(2));
            } finally {
                TenantContext.clear();
            }
        }

        /**
         * Test: getUserById with TenantContext uses org-scoped repository.
         */
        @Test
        @Order(62)
        @DisplayName("Get user by ID with TenantContext uses org-scoped repository")
        void shouldGetUserByIdWithTenantContext() {
            Users user = Users.builder().id(uid(1)).username("orguser").build();
            UserDTO dto = new UserDTO(uid(1), "orguser", "password1", uid(1), uid(1), null, null);

            TenantContext.set(uid(9));
            try {
                when(usersRepository.findByIdAndOrganizationId(uid(1), uid(9))).thenReturn(Optional.of(user));
                when(userMapper.toDTO(user)).thenReturn(dto);

                UserDTO result = userService.getUserById(uid(1));

                assertEquals("orguser", result.username());
                verify(usersRepository).findByIdAndOrganizationId(uid(1), uid(9));
            } finally {
                TenantContext.clear();
            }
        }

        /**
         * Test: updateUserPartial with TenantContext resolves manager via org-scoped repository.
         */
        @Test
        @Order(63)
        @DisplayName("Update user partial with TenantContext resolves manager via org-scoped repository")
        void shouldUpdateManagerWithTenantContext() {
            Users user = Users.builder().id(uid(1)).username("user").build();
            Managers manager = Managers.builder().id(uid(5)).build();

            TenantContext.set(uid(3));
            try {
                when(usersRepository.findByIdAndOrganizationId(uid(1), uid(3))).thenReturn(Optional.of(user));
                when(managersRepository.findByIdAndOrganizationId(uid(5), uid(3))).thenReturn(Optional.of(manager));
                when(usersRepository.save(user)).thenReturn(user);

                Users result = userService.updateUserPartial(uid(1), null, null, uid(5), null);

                assertEquals(manager, result.getManager());
                verify(managersRepository).findByIdAndOrganizationId(uid(5), uid(3));
            } finally {
                TenantContext.clear();
            }
        }

    }

    @org.junit.jupiter.api.Nested
    @DisplayName("Pending invitations")
    class PendingInvites {

        @Test
        @DisplayName("lists who was invited, for which responsabile, until when, and never the link")
        void listsPendingInvites() {
            InviteToken invite = InviteToken.builder().id(uid(40)).token("hash").username("giorgio@acme.example")
                    .role("MANAGER").managerId(uid(1)).expiryDate(LocalDateTime.of(2027, Month.JANUARY, 2, 11, 0)).build();
            when(inviteTokenRepository.findPendingForOrganization(eq(TENANT), any())).thenReturn(List.of(invite));
            when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT))
                    .thenReturn(Optional.of(Managers.builder().id(uid(1)).firstName("Giorgio").lastName("Bianchi").build()));

            List<com.donatodev.bcm_backend.dto.PendingInviteDTO> pending = userService.pendingInvites();

            assertEquals(List.of(new com.donatodev.bcm_backend.dto.PendingInviteDTO(uid(40), "giorgio@acme.example",
                    "Giorgio Bianchi", LocalDateTime.of(2027, Month.JANUARY, 2, 11, 0))), pending);
        }

        @Test
        @DisplayName("cancels a pending invitation: deleted, and written in the audit log")
        void cancelsAPendingInvite() {
            InviteToken invite = InviteToken.builder().id(uid(40)).token("hash").username("giorgio@acme.example")
                    .role("MANAGER").managerId(uid(1)).used(false).build();
            when(inviteTokenRepository.findByIdInOrganization(uid(40), TENANT)).thenReturn(Optional.of(invite));

            userService.cancelInvite(uid(40));

            verify(inviteTokenRepository).delete(invite);
            verify(auditLogService).save(eq("INVITE_CANCELLED"), eq("Manager"), eq(uid(1)), any(), eq(TENANT),
                    eq("username=giorgio@acme.example"));
        }

        @Test
        @DisplayName("refuses an invitation of another organization, or one already accepted, as not found")
        void refusesForeignOrAccepted() {
            when(inviteTokenRepository.findByIdInOrganization(uid(41), TENANT)).thenReturn(Optional.empty());
            InviteToken accepted = InviteToken.builder().id(uid(42)).used(true).build();
            when(inviteTokenRepository.findByIdInOrganization(uid(42), TENANT)).thenReturn(Optional.of(accepted));

            UUID missing = uid(41);
            UUID alreadyAccepted = uid(42);
            assertThrows(UserNotFoundException.class, () -> userService.cancelInvite(missing));
            assertThrows(UserNotFoundException.class, () -> userService.cancelInvite(alreadyAccepted));
            verify(inviteTokenRepository, never()).delete(any());
        }
    }

    @Test
    @DisplayName("Names the person in the notices when the responsabile profile has a name")
    void namesThePersonInTheNotice() {
        Organization organization = Organization.builder().id(TENANT).name("Prova Interfaccia S.r.l.").build();
        Managers manager = Managers.builder().id(uid(1)).firstName("Giorgio").lastName("Bianchi").organization(organization).build();
        Users admin = new Users();
        admin.setManager(Managers.builder().email("boss@acme.example").build());
        when(usersRepository.existsByUsername("giorgio@acme.example")).thenReturn(false);
        when(managersRepository.findByIdAndOrganizationId(uid(1), TENANT)).thenReturn(Optional.of(manager));
        when(usersRepository.findByOrganizationIdAndRoleRole(TENANT, "ADMIN")).thenReturn(List.of(admin));

        userService.inviteUser("giorgio@acme.example", "MANAGER", uid(1));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendEmail(eq("boss@acme.example"),
                eq("Prova Interfaccia S.r.l.: invito inviato a giorgio@acme.example"), body.capture());
        assertTrue(body.getValue().contains("<strong>Giorgio Bianchi (giorgio@acme.example)</strong>"));
        assertTrue(body.getValue().contains("Impostazioni &rarr; Utenti"));
    }
}
