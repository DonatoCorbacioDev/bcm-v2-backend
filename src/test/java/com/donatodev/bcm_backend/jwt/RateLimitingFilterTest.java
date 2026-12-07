package com.donatodev.bcm_backend.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import com.donatodev.bcm_backend.security.SecurityEvents;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;

@ExtendWith(MockitoExtension.class)
class RateLimitingFilterTest {

    private RateLimitingFilter filter;
    @Mock private SecurityEvents securityEvents;

    @BeforeEach
    void setup() {
        // Same class that backs the `test` Spring profile in production wiring
        // (InMemoryRateLimiterConfig) — no divergence between this test double and reality.
        filter = new RateLimitingFilter(new InMemoryRateLimitBucketSource(), securityEvents);
        ReflectionTestUtils.setField(filter, "requestsPerMinute", 2);
        ReflectionTestUtils.setField(filter, "attemptsPerMinute", 2);
        ReflectionTestUtils.setField(filter, "refreshRequestsPerMinute", 4);
    }

    @Test
    @DisplayName("each action has its own counter: a used-up login leaves the 2FA code and the reset link free")
    void eachActionHasItsOwnCounter() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        for (int i = 0; i < 2; i++) {
            filter.doFilter(loginRequest(), new MockHttpServletResponse(), chain);
        }
        MockHttpServletResponse blockedLogin = new MockHttpServletResponse();
        filter.doFilter(loginRequest(), blockedLogin, chain);

        MockHttpServletResponse verify = new MockHttpServletResponse();
        filter.doFilter(pathRequest("/auth/2fa/verify"), verify, chain);
        MockHttpServletResponse reset = new MockHttpServletResponse();
        filter.doFilter(pathRequest("/auth/reset-password"), reset, chain);

        assertEquals(429, blockedLogin.getStatus());
        assertEquals(200, verify.getStatus());
        assertEquals(200, reset.getStatus());
    }

    @Test
    @DisplayName("attempts with a secret get the higher limit, actions that send an email keep the low one")
    void attemptsAreLimitedHigherThanEmails() throws Exception {
        ReflectionTestUtils.setField(filter, "attemptsPerMinute", 4);
        FilterChain chain = mock(FilterChain.class);
        for (int i = 0; i < 4; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(loginRequest(), response, chain);
            assertEquals(200, response.getStatus(), "an office signing in together is let in");
        }
        for (int i = 0; i < 2; i++) {
            filter.doFilter(pathRequest("/auth/forgot-password"), new MockHttpServletResponse(), chain);
        }
        MockHttpServletResponse blockedEmail = new MockHttpServletResponse();
        filter.doFilter(pathRequest("/auth/forgot-password"), blockedEmail, chain);
        MockHttpServletResponse blockedLogin = new MockHttpServletResponse();
        filter.doFilter(loginRequest(), blockedLogin, chain);

        assertEquals(429, blockedEmail.getStatus());
        assertEquals(429, blockedLogin.getStatus());
    }

    private MockHttpServletRequest loginRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/login");
        request.setServletPath("/auth/login");
        request.setRemoteAddr("192.168.1.1");
        return request;
    }

    private MockHttpServletRequest registerRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/organizations/register");
        request.setServletPath("/organizations/register");
        request.setRemoteAddr("192.168.1.1");
        return request;
    }

    private MockHttpServletRequest otherRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/auth/me");
        request.setServletPath("/auth/me");
        request.setRemoteAddr("192.168.1.1");
        return request;
    }

    private MockHttpServletRequest pathRequest(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setServletPath(path);
        request.setRemoteAddr("192.168.1.1");
        return request;
    }

    @Test
    @DisplayName("the 2FA code check is rate limited like the password: 6 digits are guessable otherwise")
    void twoFactorVerifyIsRateLimited() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        for (int i = 0; i < 2; i++) {
            filter.doFilter(pathRequest("/auth/2fa/verify"), new MockHttpServletResponse(), chain);
        }
        MockHttpServletResponse blocked = new MockHttpServletResponse();
        filter.doFilter(pathRequest("/auth/2fa/verify"), blocked, chain);

        assertEquals(429, blocked.getStatus());
        // Written by hand: UTF-8 declared, never the servlet's ISO-8859-1 (ASVS 4.1.1).
        assertEquals("application/json;charset=UTF-8", blocked.getContentType().replace(" ", ""));
    }

    @Test
    void loginExhaustionDoesNotBlockRefreshAndRefreshHasItsOwnLimit() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        for (int i = 0; i < 2; i++) {
            filter.doFilter(loginRequest(), new MockHttpServletResponse(), chain);
        }
        MockHttpServletResponse blockedLogin = new MockHttpServletResponse();
        filter.doFilter(loginRequest(), blockedLogin, chain);
        assertEquals(429, blockedLogin.getStatus());
        for (int i = 0; i < 4; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(pathRequest("/auth/refresh"), response, chain);
            assertEquals(200, response.getStatus());
        }
        MockHttpServletResponse blockedRefresh = new MockHttpServletResponse();
        filter.doFilter(pathRequest("/auth/refresh"), blockedRefresh, chain);
        assertEquals(429, blockedRefresh.getStatus());
        verify(chain, times(6)).doFilter(any(), any());
    }

    @Test
    void refreshExhaustionDoesNotConsumeLoginBudgetOrOtherIpBudget() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        for (int i = 0; i < 4; i++) {
            filter.doFilter(pathRequest("/auth/refresh"), new MockHttpServletResponse(), chain);
        }
        MockHttpServletResponse blocked = new MockHttpServletResponse();
        filter.doFilter(pathRequest("/auth/refresh"), blocked, chain);
        assertEquals(429, blocked.getStatus());
        for (int i = 0; i < 2; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(loginRequest(), response, chain);
            assertEquals(200, response.getStatus());
        }
        MockHttpServletResponse blockedLogin = new MockHttpServletResponse();
        filter.doFilter(loginRequest(), blockedLogin, chain);
        assertEquals(429, blockedLogin.getStatus());
        MockHttpServletRequest otherIp = pathRequest("/auth/refresh");
        otherIp.setRemoteAddr("10.0.0.2");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(otherIp, response, chain);
        assertEquals(200, response.getStatus());
        verify(chain, times(7)).doFilter(any(), any());
    }

    @Nested
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    @DisplayName("Unit Test: RateLimitingFilter")
    @SuppressWarnings("unused")
    class RateLimitingLogic {

        @Test
        @Order(1)
        @DisplayName("Requests within limit pass through to filter chain")
        void shouldPassThroughWithinLimit() throws Exception {
            FilterChain chain = mock(FilterChain.class);

            for (int i = 0; i < 2; i++) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                filter.doFilter(loginRequest(), response, chain);
                assertNotEquals(HttpServletResponse.SC_UNAUTHORIZED,
                        response.getStatus(), "Request " + (i + 1) + " should not be rate-limited");
            }

            verify(chain, times(2)).doFilter(any(), any());
        }

        @Test
        @Order(2)
        @DisplayName("Request exceeding limit returns 429 and does not call chain")
        void shouldBlock429WhenLimitExceeded() throws Exception {
            FilterChain chain = mock(FilterChain.class);

            // Exhaust the 2-token bucket
            for (int i = 0; i < 2; i++) {
                filter.doFilter(loginRequest(), new MockHttpServletResponse(), chain);
            }

            MockHttpServletResponse blocked = new MockHttpServletResponse();
            filter.doFilter(loginRequest(), blocked, chain);

            assertEquals(429, blocked.getStatus());
            verify(chain, times(2)).doFilter(any(), any()); // chain NOT called for 3rd
        }

        @Test
        @Order(3)
        @DisplayName("/organizations/register (sign-up) is also rate-limited")
        void shouldRateLimitRegister() throws Exception {
            FilterChain chain = mock(FilterChain.class);

            for (int i = 0; i < 2; i++) {
                filter.doFilter(registerRequest(), new MockHttpServletResponse(), chain);
            }

            MockHttpServletResponse blocked = new MockHttpServletResponse();
            filter.doFilter(registerRequest(), blocked, chain);

            assertEquals(429, blocked.getStatus());
        }

        @Test
        @Order(4)
        @DisplayName("Other endpoints bypass rate limiting entirely")
        void shouldNotRateLimitOtherPaths() throws Exception {
            FilterChain chain = mock(FilterChain.class);

            for (int i = 0; i < 10; i++) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                filter.doFilter(otherRequest(), response, chain);
                assertNotEquals(429, response.getStatus());
            }

            verify(chain, times(10)).doFilter(any(), any());
        }

        @Test
        @Order(6)
        @DisplayName("/auth/forgot-password, /auth/reset-password and /auth/complete-invite are rate-limited")
        void shouldRateLimitOtherSensitiveAuthEndpoints() throws Exception {
            FilterChain chain = mock(FilterChain.class);

            for (String path : new String[]{
                    "/auth/forgot-password", "/auth/reset-password",
                    "/auth/complete-invite"}) {
                for (int i = 0; i < 2; i++) {
                    filter.doFilter(pathRequest(path), new MockHttpServletResponse(), chain);
                }

                MockHttpServletResponse blocked = new MockHttpServletResponse();
                filter.doFilter(pathRequest(path), blocked, chain);

                assertEquals(429, blocked.getStatus(), path + " should be rate-limited");
            }
        }

        @Test
        @DisplayName("/users/invite is rate-limited (each call sends an email), on a budget apart from the login's")
        void shouldRateLimitInvitesApartFromLogin() throws Exception {
            FilterChain chain = mock(FilterChain.class);
            MockHttpServletRequest invite = pathRequest("/users/invite");
            invite.setRemoteAddr("10.9.9.9");
            MockHttpServletRequest login = loginRequest();
            login.setRemoteAddr("10.9.9.9");

            for (int i = 0; i < 2; i++) {
                filter.doFilter(invite, new MockHttpServletResponse(), chain);
            }
            MockHttpServletResponse blockedInvite = new MockHttpServletResponse();
            filter.doFilter(invite, blockedInvite, chain);
            MockHttpServletResponse login1 = new MockHttpServletResponse();
            filter.doFilter(login, login1, chain);

            assertEquals(429, blockedInvite.getStatus());
            assertNotEquals(429, login1.getStatus(), "sending invites must not lock the admin's own login");
        }

        @Test
        @DisplayName("the 2FA setup after a login is rate-limited on its own budget: setting it up never locks the login")
        void shouldRateLimitEnrollmentApartFromLogin() throws Exception {
            FilterChain chain = mock(FilterChain.class);
            MockHttpServletRequest enroll = pathRequest("/auth/2fa/enroll/confirm");
            enroll.setRemoteAddr("10.8.8.8");
            MockHttpServletRequest login = loginRequest();
            login.setRemoteAddr("10.8.8.8");

            for (int i = 0; i < 2; i++) {
                filter.doFilter(enroll, new MockHttpServletResponse(), chain);
            }
            MockHttpServletResponse blockedEnroll = new MockHttpServletResponse();
            filter.doFilter(enroll, blockedEnroll, chain);
            MockHttpServletResponse login1 = new MockHttpServletResponse();
            filter.doFilter(login, login1, chain);

            assertEquals(429, blockedEnroll.getStatus());
            assertNotEquals(429, login1.getStatus(), "setting 2FA up must not use up the login's budget");
        }

        @Test
        @Order(5)
        @DisplayName("Different IPs have independent buckets")
        void shouldTrackBucketsPerIp() throws Exception {
            FilterChain chain = mock(FilterChain.class);

            MockHttpServletRequest ip1 = loginRequest();
            ip1.setRemoteAddr("10.0.0.1");

            MockHttpServletRequest ip2 = loginRequest();
            ip2.setRemoteAddr("10.0.0.2");

            // Exhaust ip1 bucket
            for (int i = 0; i < 2; i++) {
                filter.doFilter(ip1, new MockHttpServletResponse(), chain);
            }
            MockHttpServletResponse blockedIp1 = new MockHttpServletResponse();
            filter.doFilter(ip1, blockedIp1, chain);
            assertEquals(429, blockedIp1.getStatus());

            // ip2 bucket is independent — should pass
            MockHttpServletResponse ip2response = new MockHttpServletResponse();
            filter.doFilter(ip2, ip2response, chain);
            assertNotEquals(429, ip2response.getStatus());
        }

        @Test
        @Order(7)
        @DisplayName("A bucket source that rejects everything still returns 429 (delegation sanity check)")
        void shouldDelegateToBucketSource() throws Exception {
            RateLimitBucketSource alwaysReject = (key, limit) -> false;
            RateLimitingFilter rejectingFilter = new RateLimitingFilter(alwaysReject, securityEvents);
            ReflectionTestUtils.setField(rejectingFilter, "requestsPerMinute", 5);

            FilterChain chain = mock(FilterChain.class);
            MockHttpServletResponse response = new MockHttpServletResponse();
            rejectingFilter.doFilter(loginRequest(), response, chain);

            assertEquals(429, response.getStatus());
            verify(chain, times(0)).doFilter(any(), any());
            // OWASP API6: the refusal is counted for the weekly abuse report.
            verify(securityEvents).recordEvent(SecurityEvents.Type.RATE_LIMITED, "/auth/login");
        }
    }
}
