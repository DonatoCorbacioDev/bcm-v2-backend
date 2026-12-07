package com.donatodev.bcm_backend.controller;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.donatodev.bcm_backend.auth.ReauthenticationService;
import com.donatodev.bcm_backend.dto.OrganizationDTO;
import com.donatodev.bcm_backend.jwt.JwtUtils;
import com.donatodev.bcm_backend.service.CustomUserDetailsService;
import com.donatodev.bcm_backend.service.OrganizationExportService;
import com.donatodev.bcm_backend.service.OrganizationService;

/**
 * The data export streams its ZIP on an async dispatch, which a real server
 * runs through the security chain a second time without the bearer token.
 * MockMvc with a mock user never showed it: the 07/12 local run got a
 * truncated download and "Access Denied" after the response had started.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ExportOverHttpTest {

    private static final String TOKEN = "signed-in-admin";
    private static final byte[] ZIP_BODY = "zip-bytes-for-test".getBytes(StandardCharsets.US_ASCII);

    @Autowired
    private TestRestTemplate restTemplate;

    @MockitoBean
    private JwtUtils jwtUtils;

    @MockitoBean
    private CustomUserDetailsService userDetailsService;

    @MockitoBean
    private ReauthenticationService reauthenticationService;

    @MockitoBean
    private OrganizationService organizationService;

    @MockitoBean
    private OrganizationExportService exportService;

    @BeforeEach
    void signIn() throws Exception {
        User admin = new User("admin", "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        when(jwtUtils.getUsernameFromToken(TOKEN)).thenReturn("admin");
        when(jwtUtils.getOrganizationIdFromToken(TOKEN)).thenReturn(uid(1));
        when(userDetailsService.loadUserByUsername(anyString(), any())).thenReturn(admin);
        when(jwtUtils.validateToken(TOKEN, admin)).thenReturn(true);
        when(organizationService.getMyOrganization()).thenReturn(
                new OrganizationDTO(uid(1), "Prova", "prova", null, null, null, null, false, null));
        doAnswer(inv -> {
            inv.getArgument(1, OutputStream.class).write(ZIP_BODY);
            return null;
        }).when(exportService).writeExport(eq(uid(1)), any(OutputStream.class));
    }

    @Test
    @DisplayName("a signed-in admin downloads the whole export, not a cut-off file")
    void exportCompletes() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(TOKEN);

        ResponseEntity<byte[]> response = restTemplate.exchange(
                "/organizations/me/export", HttpMethod.GET, new HttpEntity<>(headers), byte[].class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(ZIP_BODY);
    }

    @Test
    @DisplayName("without a token the export still answers 401")
    void anonymousStill401() {
        ResponseEntity<String> response = restTemplate.getForEntity("/organizations/me/export", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
