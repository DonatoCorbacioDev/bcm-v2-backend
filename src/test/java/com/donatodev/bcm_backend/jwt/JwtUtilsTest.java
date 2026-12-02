package com.donatodev.bcm_backend.jwt;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import java.util.UUID;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.context.ActiveProfiles;

import com.donatodev.bcm_backend.entity.Organization;
import com.donatodev.bcm_backend.entity.Roles;
import com.donatodev.bcm_backend.entity.SubscriptionTier;
import com.donatodev.bcm_backend.entity.Users;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SignatureException;

/**
 * Unit tests for {@link JwtUtils} class.
 * <p>
 * Tests JWT token generation, validation, extraction, and edge cases including
 * token expiration and tampering scenarios. Updated for JJWT 0.12.6 API
 * compatibility.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class JwtUtilsTest {

    @Autowired
    private JwtUtils jwtUtils;

    @Value("${jwt.secret}")
    private String jwtSecret;

    private Users testUser;
    private Roles testRole;
    private User springUser;

    @BeforeEach
    @SuppressWarnings("unused")
    void setUp() {
        // Create test role
        testRole = Roles.builder()
                .id(uid(1))
                .role("ADMIN")
                .build();

        // Create test user
        testUser = Users.builder()
                .id(uid(1))
                .username("john")
                .passwordHash("hashedPassword")
                .role(testRole)
                .verified(true)
                .build();

        // The signed-in user as the filter loads it: the account's id is what
        // the token's uid claim is checked against.
        springUser = new com.donatodev.bcm_backend.security.AuthenticatedUser(
                uid(1), "john", "password", List.of(() -> "ROLE_ADMIN"), null);
    }

    @Test
    @DisplayName("Refuses to sign a token for a principal that isn't a UserDetails")
    void shouldRejectNonUserDetailsPrincipal() {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("john", null);

        assertThrows(IllegalArgumentException.class, () -> jwtUtils.generateJwtToken(auth));
    }

    /**
     * Test: Generate and validate JWT token from Authentication.
     */
    @Test
    @Order(1)
    @DisplayName("Generate and validate JWT token from Authentication")
    void shouldGenerateAndValidateTokenFromAuthentication() {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(springUser, null);

        // Use the correct method for Authentication object
        String token = jwtUtils.generateJwtToken(auth);

        assertNotNull(token);
        assertEquals("john", jwtUtils.getUsernameFromToken(token));
        assertTrue(jwtUtils.validateToken(token, springUser));
    }

    /**
     * Test: Generate and validate token from Users entity.
     */
    @Test
    @Order(2)
    @DisplayName("Generate and validate JWT token from Users entity")
    void shouldGenerateAndValidateTokenFromUserEntity() {
        String token = jwtUtils.generateToken(testUser);

        assertNotNull(token);
        assertEquals("john", jwtUtils.getUsernameFromToken(token));

        assertTrue(jwtUtils.validateToken(token, springUser));
    }

    /**
     * Test: Should throw SignatureException if the token is tampered.
     */
    @Test
    @Order(3)
    @DisplayName("Token should be invalid if tampered")
    void shouldFailValidationForTamperedToken() {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(springUser, null);

        // Use the correct method for Authentication object
        String token = jwtUtils.generateJwtToken(auth);

        String tampered = token + "123";

        Throwable ex = assertThrows(SignatureException.class, () -> jwtUtils.getUsernameFromToken(tampered));
        assertNotNull(ex);
    }

    /**
     * Test: Should detect expired token using mocked clock.
     */
    @Test
    @Order(4)
    @DisplayName("Token should be invalid when expired")
    void shouldFailValidationForExpiredToken() {
        // Generate a token with current time
        String token = jwtUtils.generateToken(testUser);

        // Move clock forward beyond expiration (default is usually 86400000ms = 24h)
        Clock futureClock = Clock.fixed(
                Instant.parse("2030-01-01T00:00:00Z"), // Far future — beyond any token's expiry
                ZoneId.systemDefault()
        );

        // Set the future clock to make the token appear expired
        jwtUtils.setClock(futureClock);

        // The token should now be invalid because it's "expired"
        assertFalse(jwtUtils.validateToken(token, springUser));

        // Reset clock for other tests
        jwtUtils.setClock(Clock.fixed(Instant.parse("2027-01-15T12:00:00Z"), ZoneId.of("UTC")));
    }

    /**
     * Test: Extract username from valid token.
     */
    @Test
    @Order(5)
    @DisplayName("Should extract username from valid token")
    void shouldExtractUsernameFromValidToken() {
        String token = jwtUtils.generateToken(testUser);

        String extractedUsername = jwtUtils.getUsernameFromToken(token);

        assertEquals("john", extractedUsername);
    }

    /**
     * Test: Validate token structure without user details.
     */
    @Test
    @Order(6)
    @DisplayName("Should validate token structure")
    void shouldValidateTokenStructure() {
        String token = jwtUtils.generateToken(testUser);

        assertTrue(jwtUtils.validateJwtToken(token, springUser));

        // Invalid token should return false
        assertFalse(jwtUtils.validateJwtToken("invalid.token.here", springUser));
    }

    /**
     * Test: generateTokenFromUser method.
     */
    @Test
    @Order(7)
    @DisplayName("Should generate token from user entity")
    void shouldGenerateTokenFromUser() {
        String token = jwtUtils.generateTokenFromUser(testUser);

        assertNotNull(token);
        assertEquals("john", jwtUtils.getUsernameFromToken(token));
    }

    /**
     * Test: Both generateToken methods should produce equivalent results.
     */
    @Test
    @Order(8)
    @DisplayName("generateToken and generateTokenFromUser should be equivalent")
    void shouldProduceEquivalentTokens() {
        // Generate tokens using both methods
        String token1 = jwtUtils.generateToken(testUser);
        String token2 = jwtUtils.generateTokenFromUser(testUser);

        // Both should be valid and extract the same username
        assertNotNull(token1);
        assertNotNull(token2);

        assertEquals(jwtUtils.getUsernameFromToken(token1),
                jwtUtils.getUsernameFromToken(token2));

        assertTrue(jwtUtils.validateToken(token1, springUser));
        assertTrue(jwtUtils.validateToken(token2, springUser));
    }

    /**
     * Test: getClock should return the current clock instance.
     */
    @Test
    @Order(9)
    @DisplayName("Should return clock instance")
    void shouldReturnClockInstance() {
        Clock clock = jwtUtils.getClock();

        assertNotNull(clock);
        // Verify it's a working clock by checking it can provide an instant
        assertNotNull(clock.instant());
    }

    /**
     * Test: validateJwtToken should catch and handle MalformedJwtException.
     */
    @Test
    @Order(10)
    @DisplayName("Should handle malformed token in validateJwtToken(String, UserDetails)")
    void shouldHandleMalformedTokenInValidateJwtToken() {
        // Test with various malformed tokens
        assertFalse(jwtUtils.validateJwtToken("", springUser));
        assertFalse(jwtUtils.validateJwtToken("not.a.token", springUser));
        assertFalse(jwtUtils.validateJwtToken("malformed", springUser));
        assertFalse(jwtUtils.validateJwtToken("header.payload", springUser)); // Missing signature
    }

    /**
     * Test: validateJwtToken should catch and handle SignatureException.
     */
    @Test
    @Order(11)
    @DisplayName("Should handle signature validation failure in validateJwtToken(String, UserDetails)")
    void shouldHandleSignatureExceptionInValidateJwtToken() {
        String token = jwtUtils.generateToken(testUser);

        // Tamper with the token by appending characters
        String tamperedToken = token + "tampered";

        // This should catch SignatureException and return false
        assertFalse(jwtUtils.validateJwtToken(tamperedToken, springUser));
    }

    /**
     * Test: validateJwtToken with UserDetails should catch generic exceptions.
     */
    @Test
    @Order(12)
    @DisplayName("Should handle exception in validateJwtToken(String, UserDetails)")
    void shouldHandleExceptionInValidateJwtTokenWithUserDetails() {
        // Use a completely malformed token that will cause an exception during parsing
        String malformedToken = "not.a.valid.jwt.token.at.all";

        // This should catch the exception and return false
        assertFalse(jwtUtils.validateJwtToken(malformedToken, springUser));
    }

    /**
     * Test: getUsernameFromJwtToken should be an alias for
     * getUsernameFromToken.
     */
    @Test
    @Order(13)
    @DisplayName("getUsernameFromJwtToken should work correctly")
    void shouldExtractUsernameUsingAlternativeMethod() {
        String token = jwtUtils.generateToken(testUser);

        String username = jwtUtils.getUsernameFromJwtToken(token);

        assertEquals("john", username);
    }

    /**
     * Test: getExpirationInstantFromToken should return expiration instant.
     */
    @Test
    @Order(14)
    @DisplayName("Should extract expiration instant from token")
    void shouldExtractExpirationDate() {
        String token = jwtUtils.generateToken(testUser);

        Instant expirationInstant = jwtUtils.getExpirationInstantFromToken(token);

        assertNotNull(expirationInstant);
        // Expiration should be after a well-known past date
        assertTrue(expirationInstant.isAfter(Instant.EPOCH));
    }

    /**
     * Test: validateJwtToken(String, UserDetails) should return false for null or empty
     * token.
     */
    @Test
    @Order(15)
    @DisplayName("Should handle null or empty token gracefully")
    void shouldHandleNullOrEmptyToken() {
        // Empty token should return false (catches IllegalArgumentException)
        assertFalse(jwtUtils.validateJwtToken("", springUser));

        // Malformed tokens should also return false
        assertFalse(jwtUtils.validateJwtToken("invalid", springUser));
        assertFalse(jwtUtils.validateJwtToken("invalid.token", springUser));
    }

    /**
     * Test: validateJwtToken(String, UserDetails) should handle expired token.
     */
    @Test
    @Order(16)
    @DisplayName("Should handle expired token in validateJwtToken(String, UserDetails)")
    void shouldHandleExpiredTokenInValidateJwtTokenString() {
        // Create a clock set in the past to generate an already-expired token
        Clock pastClock = Clock.fixed(
                Instant.parse("2020-01-15T12:00:00Z").minusSeconds(86500), // More than 24 hours ago
                ZoneId.systemDefault()
        );

        // Generate token with past clock (already expired)
        jwtUtils.setClock(pastClock);
        String expiredToken = jwtUtils.generateToken(testUser);

        // Reset clock to fixed reference time
        jwtUtils.setClock(Clock.fixed(Instant.parse("2027-01-15T12:00:00Z"), ZoneId.of("UTC")));

        // This should catch ExpiredJwtException and return false
        assertFalse(jwtUtils.validateJwtToken(expiredToken, springUser));
    }

    /**
     * Test: validateToken should return false when username doesn't match.
     */
    @Test
    @Order(17)
    @DisplayName("Should return false when token username doesn't match UserDetails")
    void shouldReturnFalseWhenUsernameDoesNotMatch() {
        // Generate a token for testUser (username: "john")
        String token = jwtUtils.generateToken(testUser);

        // Create a different Spring Security user with a different username
        User differentUser = new User("differentUsername", "password", List.of(() -> "ROLE_ADMIN"));

        // Validate the token with a different username
        // Should return false because username doesn't match
        assertFalse(jwtUtils.validateToken(token, differentUser));
    }

    @Test
    @Order(18)
    @DisplayName("generateTokenFromUser with organization embeds orgId claim")
    void shouldGenerateTokenWithOrgIdAndExtractIt() {
        Organization org = Organization.builder()
                .id(uid(7)).name("Acme").slug("acme")
                .subscriptionTier(SubscriptionTier.FREE).build();

        Users userWithOrg = Users.builder()
                .id(uid(2)).username("orguser").passwordHash("hash")
                .role(testRole).verified(true).organization(org).build();

        String token = jwtUtils.generateTokenFromUser(userWithOrg);

        assertNotNull(token);
        UUID orgId = jwtUtils.getOrganizationIdFromToken(token);
        assertEquals(uid(7), orgId);
    }

    @Test
    @Order(19)
    @DisplayName("getOrganizationIdFromToken returns null when no orgId claim")
    void shouldReturnNullOrgIdWhenClaimAbsent() {
        // testUser has no organization → orgId claim is null
        String token = jwtUtils.generateTokenFromUser(testUser);

        UUID orgId = jwtUtils.getOrganizationIdFromToken(token);

        org.junit.jupiter.api.Assertions.assertNull(orgId);
    }

    /**
     * A token without an expiry is refused everywhere, as a clean JWT error:
     * the two-factor step checks read no expiry of their own, so without this
     * an MFA-pending token with no exp would be good forever.
     */
    @Test
    @DisplayName("a token without exp or iat is refused, the two-factor step one too")
    void tokenWithoutExpiryOrIssueTimeIsRefused() {
        javax.crypto.SecretKey key = Keys.hmacShaKeyFor(Decoders.BASE64.decode(jwtSecret));
        java.util.Date now = new java.util.Date();
        String noExpiry = Jwts.builder().issuer(JwtUtils.ISSUER).audience().add(JwtUtils.AUDIENCE_MFA).and()
                .subject("john").issuedAt(now).claim("mfaPending", true).signWith(key).compact();
        String noIssueTime = Jwts.builder().issuer(JwtUtils.ISSUER).audience().add(JwtUtils.AUDIENCE_MFA).and()
                .subject("john").expiration(new java.util.Date(now.getTime() + 60_000))
                .claim("mfaPending", true).signWith(key).compact();

        for (String token : java.util.List.of(noExpiry, noIssueTime)) {
            assertFalse(jwtUtils.isMfaPendingToken(token));
            assertFalse(jwtUtils.validateJwtToken(token, springUser));
            org.junit.jupiter.api.Assertions.assertThrows(io.jsonwebtoken.MissingClaimException.class,
                    () -> jwtUtils.getUsernameFromToken(token));
        }
    }

    @Test
    @Order(19)
    @DisplayName("getOrganizationIdFromToken returns null when the orgId claim is text but not a UUID")
    void shouldReturnNullOrgIdWhenClaimIsNotAUuid() {
        // Signed with the real key, so only the claim's content is wrong.
        String token = Jwts.builder()
                .issuer(JwtUtils.ISSUER)
                .subject("orguser")
                .issuedAt(new java.util.Date())
                .expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
                .claim("orgId", "not-a-uuid")
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(jwtSecret)))
                .compact();

        org.junit.jupiter.api.Assertions.assertNull(jwtUtils.getOrganizationIdFromToken(token));
    }

    @Test
    @Order(20)
    @DisplayName("generateMfaPendingToken with no organization embeds a null orgId claim")
    void shouldGenerateMfaPendingTokenWithoutOrganization() {
        // testUser has no organization → orgId claim is null
        String token = jwtUtils.generateMfaPendingToken(testUser);

        assertNotNull(token);
        assertTrue(jwtUtils.isMfaPendingToken(token));
        org.junit.jupiter.api.Assertions.assertNull(jwtUtils.getOrganizationIdFromToken(token));
    }

    @Test
    @Order(20)
    @DisplayName("a token issued before the user's last credential change is refused; the same second or later is accepted")
    void shouldRefuseTokenIssuedBeforeCredentialsChanged() {
        String token = jwtUtils.generateToken(testUser);
        long issuedAt = Jwts.parser().verifyWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(jwtSecret))).build()
                .parseSignedClaims(token).getPayload().getIssuedAt().toInstant().getEpochSecond();
        List<org.springframework.security.core.GrantedAuthority> roles = List.of(() -> "ROLE_ADMIN");

        assertFalse(jwtUtils.validateJwtToken(token,
                new com.donatodev.bcm_backend.security.AuthenticatedUser(uid(1), "john", "x", roles, issuedAt + 1)));
        assertTrue(jwtUtils.validateJwtToken(token,
                new com.donatodev.bcm_backend.security.AuthenticatedUser(uid(1), "john", "x", roles, issuedAt)));
        assertTrue(jwtUtils.validateJwtToken(token,
                new com.donatodev.bcm_backend.security.AuthenticatedUser(uid(1), "john", "x", roles, null)));
        assertTrue(jwtUtils.validateJwtToken(token, springUser));
    }

    @Test
    @DisplayName("a token is accepted only for the account it was issued to, not for another one holding its username now")
    void shouldRefuseTokenForAnotherAccountWithTheSameUsername() {
        String token = jwtUtils.generateToken(testUser);
        List<org.springframework.security.core.GrantedAuthority> roles = List.of(() -> "ROLE_ADMIN");

        // "john" renamed or deleted, and the name given to another account (uid 2).
        assertFalse(jwtUtils.validateJwtToken(token,
                new com.donatodev.bcm_backend.security.AuthenticatedUser(uid(2), "john", "x", roles, null)));
        // Fails closed: a UserDetails that carries no account id is refused.
        assertFalse(jwtUtils.validateJwtToken(token, new User("john", "password", roles)));
    }

    @Test
    @DisplayName("a session token without the uid claim (issued before 2026-11-24) is refused, and renewed by the refresh token")
    void shouldRefuseTokenWithoutUserId() {
        String token = Jwts.builder().subject("john").issuer("bcm-backend").audience().add("bcm-api").and()
                .issuedAt(new java.util.Date()).expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
                .claim("orgId", uid(9).toString())
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(jwtSecret))).compact();

        assertFalse(jwtUtils.validateJwtToken(token, springUser));
    }

    @Test
    @Order(21)
    @DisplayName("generateMfaPendingToken with organization embeds the orgId claim")
    void shouldGenerateMfaPendingTokenWithOrganization() {
        Organization org = Organization.builder()
                .id(uid(9)).name("Acme").slug("acme")
                .subscriptionTier(SubscriptionTier.FREE).build();
        Users userWithOrg = Users.builder()
                .id(uid(3)).username("mfauser").passwordHash("hash")
                .role(testRole).verified(true).organization(org).build();

        String token = jwtUtils.generateMfaPendingToken(userWithOrg);

        assertEquals(uid(9), jwtUtils.getOrganizationIdFromToken(token));
    }

    @Test
    @Order(22)
    @DisplayName("isMfaPendingToken returns false for a malformed or tampered token")
    void shouldReturnFalseForMalformedMfaPendingToken() {
        assertFalse(jwtUtils.isMfaPendingToken("not.a.valid.jwt"));

        String token = jwtUtils.generateMfaPendingToken(testUser);
        assertFalse(jwtUtils.isMfaPendingToken(token + "tampered"));
    }

    @Test
    @DisplayName("a plain Spring principal (not BCM's own) still gets a token, without the account id")
    void plainPrincipalGetsATokenWithoutUserId() {
        User plain = new User("john", "password", List.of(() -> "ROLE_ADMIN"));

        String token = jwtUtils.generateJwtToken(new UsernamePasswordAuthenticationToken(plain, null));

        assertEquals("john", jwtUtils.getUsernameFromToken(token));
        assertNull(Jwts.parser().verifyWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(jwtSecret))).build()
                .parseSignedClaims(token).getPayload().get("uid"));
    }

    @Test
    @DisplayName("a user without organization or id: the tokens carry no organization, and a confirmation is no one's")
    void userWithoutOrganization() {
        Users bare = Users.builder().username("john").build();

        assertNull(jwtUtils.getOrganizationIdFromToken(jwtUtils.generateToken(bare)));

        String setup = jwtUtils.generateMfaSetupToken(bare);
        assertTrue(jwtUtils.isMfaSetupToken(setup));
        assertNull(jwtUtils.getOrganizationIdFromToken(setup));

        String reauth = jwtUtils.generateReauthToken(bare);
        assertFalse(jwtUtils.isReauthTokenFor(reauth, "john", uid(9)));
        assertFalse(jwtUtils.isReauthTokenFor(reauth, "john", null));
    }

    @Test
    @DisplayName("a confirmation is only for its user, in its organization; a broken one is refused, never thrown")
    void reauthTokenChecks() {
        Users anna = Users.builder().id(uid(2)).username("anna")
                .organization(Organization.builder().id(uid(9)).build()).build();
        String reauth = jwtUtils.generateReauthToken(anna);

        assertTrue(jwtUtils.isReauthTokenFor(reauth, "anna", uid(9)));
        assertFalse(jwtUtils.isReauthTokenFor(reauth, "john", uid(9)));
        assertFalse(jwtUtils.isReauthTokenFor(reauth, "anna", uid(8)));
        assertFalse(jwtUtils.isReauthTokenFor(reauth + "tampered", "anna", uid(9)));
        assertFalse(jwtUtils.isReauthTokenFor("not.a.valid.jwt", "anna", uid(9)));
        assertFalse(jwtUtils.isReauthTokenFor(" ", "anna", uid(9)));
        assertFalse(jwtUtils.isReauthTokenFor(null, "anna", uid(9)));
        assertFalse(jwtUtils.isReauthTokenFor(reauth, null, uid(9)));
        // Not a session token either way round.
        assertFalse(jwtUtils.isReauthTokenFor(jwtUtils.generateToken(anna), "anna", uid(9)));
    }

    @Test
    @DisplayName("a malformed token is never a setup token")
    void malformedIsNoSetupToken() {
        assertFalse(jwtUtils.isMfaSetupToken("not.a.valid.jwt"));
        assertFalse(jwtUtils.isMfaSetupToken(jwtUtils.generateMfaPendingToken(testUser)));
    }

    @Test
    @DisplayName("the HMAC follows the key's length: 256 bits HS256, 384 HS384, 512 or more HS512")
    void algorithmFollowsTheKeyLength() {
        assertEquals(Jwts.SIG.HS256, JwtUtils.algorithmFor(Keys.hmacShaKeyFor(new byte[32])));
        assertEquals(Jwts.SIG.HS384, JwtUtils.algorithmFor(Keys.hmacShaKeyFor(new byte[48])));
        assertEquals(Jwts.SIG.HS512, JwtUtils.algorithmFor(Keys.hmacShaKeyFor(new byte[64])));
    }
}
