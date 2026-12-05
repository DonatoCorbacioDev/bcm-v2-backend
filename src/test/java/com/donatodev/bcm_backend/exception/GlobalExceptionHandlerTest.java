package com.donatodev.bcm_backend.exception;

import static com.donatodev.bcm_backend.support.TestIds.uid;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.donatodev.bcm_backend.security.SecurityConfig;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(SecurityConfig.class)
@DisplayName("GlobalExceptionHandler")
class GlobalExceptionHandlerTest {

    // Every request carries an organization (its token's); ids below exist in none.
    @org.junit.jupiter.api.BeforeEach
    void enterTenant() {
        com.donatodev.bcm_backend.support.TestTenant.use(uid(1));
    }

    @org.junit.jupiter.api.AfterEach
    void leaveTenant() {
        com.donatodev.bcm_backend.support.TestTenant.clear();
    }

    @Autowired
    private MockMvc mockMvc;

    @Nested
    @DisplayName("400 for malformed parameters (not forwarded to /error, where security would answer 401)")
    class BadParameters {

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("an identifier that is not one answers 400, naming the parameter")
        void shouldReturn400ForMalformedId() throws Exception {
            mockMvc.perform(get("/contracts/not-an-id"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Parametro non valido: id"));
        }

        @Test
        @DisplayName("a missing required query parameter answers 400, naming it")
        void shouldReturn400ForMissingParameter() {
            ResponseEntity<ApiErrorResponse> response = new GlobalExceptionHandler().handleMissingParameter(
                    new org.springframework.web.bind.MissingServletRequestParameterException("status", "String"));

            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
            assertEquals("Parametro obbligatorio mancante: status", response.getBody().message());
        }

        @Test
        @DisplayName("an upload cut short answers 400, not 500")
        void shouldReturn400ForMalformedUpload() {
            ResponseEntity<ApiErrorResponse> response = new GlobalExceptionHandler().handleMultipart(
                    new org.springframework.web.multipart.MultipartException("Failed to parse multipart servlet request"));

            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
            assertEquals(GlobalExceptionHandler.MALFORMED_UPLOAD, response.getBody().message());
        }

        @Test
        @DisplayName("a file over the limit keeps its 413")
        void fileTooLargeKeeps413() {
            ResponseEntity<ApiErrorResponse> response = new GlobalExceptionHandler().handleMultipart(
                    new org.springframework.web.multipart.MaxUploadSizeExceededException(10L * 1024 * 1024));

            assertEquals(413, response.getStatusCode().value());
        }
    }

    @Nested
    @DisplayName("an exception's text reaches the client only when this application wrote it")
    class OwnMessagesOnly {

        private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

        /** As if thrown inside the given class, e.g. Spring's. */
        private static <T extends Throwable> T thrownIn(String className, T ex) {
            ex.setStackTrace(new StackTraceElement[] {new StackTraceElement(className, "check", "X.java", 1)});
            return ex;
        }

        @Test
        @DisplayName("an IllegalArgumentException of ours keeps its message")
        void ownIllegalArgumentKeepsItsMessage() {
            ResponseEntity<ApiErrorResponse> response =
                    handler.handleIllegalArgument(new IllegalArgumentException("Username già esistente."));

            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
            assertEquals("Username già esistente.", response.getBody().message());
        }

        @Test
        @DisplayName("one from the JDK answers a fixed message, never its text")
        void jdkIllegalArgumentIsWithheld() {
            IllegalArgumentException fromJdk = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalArgumentException.class, () -> java.util.UUID.fromString("<script>"));

            ResponseEntity<ApiErrorResponse> response = handler.handleIllegalArgument(fromJdk);

            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
            assertEquals("Richiesta non valida", response.getBody().message());
        }

        @Test
        @DisplayName("one from a library, naming our classes, answers the fixed message too")
        void libraryIllegalArgumentIsWithheld() {
            IllegalArgumentException fromLibrary = thrownIn("java.lang.Enum",
                    new IllegalArgumentException("No enum constant com.donatodev.bcm_backend.entity.ContractStatus.X"));

            assertEquals("Richiesta non valida", handler.handleIllegalArgument(fromLibrary).getBody().message());
        }

        @Test
        @DisplayName("Spring's own access refusal says only that access is denied")
        void springAccessDeniedIsWithheld() {
            org.springframework.security.access.AccessDeniedException fromSpring = thrownIn(
                    "org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor",
                    new org.springframework.security.access.AccessDeniedException("Access Denied"));

            ResponseEntity<ApiErrorResponse> response = handler.handleAccessDeniedException(fromSpring,
                    new org.springframework.mock.web.MockHttpServletRequest());

            assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
            assertEquals("Accesso negato", response.getBody().message());
        }

        @Test
        @DisplayName("an authentication failure of ours keeps its message, Spring's does not")
        void authenticationMessages() {
            assertEquals("Non autorizzato: Nome utente o password non validi", handler.handleAuthenticationException(
                    new org.springframework.security.authentication.BadCredentialsException(
                            "Nome utente o password non validi")).getBody().message());

            org.springframework.security.core.AuthenticationException fromSpring = thrownIn(
                    "org.springframework.security.authentication.ProviderManager",
                    new org.springframework.security.authentication.ProviderNotFoundException(
                            "No AuthenticationProvider found for X"));
            assertEquals("Non autorizzato", handler.handleAuthenticationException(fromSpring).getBody().message());
        }

        @Test
        @DisplayName("a request without a session is told so in Italian, not in Spring's words")
        void unauthenticatedRequestGetsFixedMessage() throws Exception {
            mockMvc.perform(get("/contracts/" + uid(1)))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("Autenticazione richiesta"));
        }
    }

    @Nested
    @DisplayName("404 Not Found handlers")
    class NotFoundHandlers {

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 404 for unknown contract")
        void shouldReturn404ForUnknownContract() throws Exception {
            mockMvc.perform(get("/contracts/" + uid(999999)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.message").exists())
                    .andExpect(jsonPath("$.timestamp").exists());
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Fails closed: a request without an organization is refused (403), not widened to every organization")
        void shouldRefuseRequestWithoutOrganization() throws Exception {
            com.donatodev.bcm_backend.support.TestTenant.clear();
            mockMvc.perform(get("/contracts/" + uid(999999)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message").value("Accesso negato: organizzazione non definita"));
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 404 for unknown manager")
        void shouldReturn404ForUnknownManager() throws Exception {
            mockMvc.perform(get("/managers/" + uid(999999)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 404 for unknown user")
        void shouldReturn404ForUnknownUser() throws Exception {
            mockMvc.perform(get("/users/" + uid(999999)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 404 for unknown business area")
        void shouldReturn404ForUnknownBusinessArea() throws Exception {
            mockMvc.perform(get("/business-areas/" + uid(999999)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 404 for unknown financial type")
        void shouldReturn404ForUnknownFinancialType() throws Exception {
            mockMvc.perform(get("/financial-types/" + uid(999999)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 404 for unknown financial value")
        void shouldReturn404ForUnknownFinancialValue() throws Exception {
            mockMvc.perform(get("/financial-values/" + uid(999999)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 404 for unknown budget")
        void shouldReturn404ForUnknownBudget() throws Exception {
            mockMvc.perform(get("/budgets/" + uid(999999)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }
    }

    @Nested
    @DisplayName("400 Bad Request handlers")
    class BadRequestHandlers {

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("Should return 400 for malformed request body")
        void shouldReturn400ForMalformedBody() throws Exception {
            mockMvc.perform(post("/business-areas")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("not-valid-json{"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400));
        }

        @Test
        @DisplayName("Should return 400 for validation errors on login with missing fields")
        void shouldReturn400ForValidationError() throws Exception {
            mockMvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400));
        }
    }

    @Nested
    @DisplayName("401/403 Security handlers")
    class SecurityHandlers {

        @Test
        @DisplayName("Should return 401 when no authentication provided")
        void shouldReturn401WhenNotAuthenticated() throws Exception {
            mockMvc.perform(get("/contracts"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @WithMockUser(roles = "MANAGER")
        @DisplayName("Should return 403 when role is insufficient")
        void shouldReturn403WhenInsufficientRole() throws Exception {
            mockMvc.perform(delete("/users/" + uid(1)))
                    .andExpect(status().isForbidden());
        }
    }

    // Exercised by calling the @ControllerAdvice methods directly rather than
    // through a full HTTP flow: GlobalExceptionHandler is stateless, and
    // reaching these two specific exceptions via real endpoints would mean
    // standing up a full duplicate-invoice-upload or SEPA-IBAN-mismatch
    // scenario just to cover a one-line mapping to 409.
    @Nested
    @DisplayName("409 Conflict handlers")
    class ConflictHandlers {

        private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

        @Test
        @DisplayName("Should return 409 for a duplicate invoice")
        void shouldReturn409ForDuplicateInvoice() {
            ResponseEntity<ApiErrorResponse> response =
                    handler.handleDuplicateInvoice(new DuplicateInvoiceException("already uploaded"));

            assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
            assertEquals("already uploaded", response.getBody().message());
        }

        @Test
        @DisplayName("Should return 409 with its message for a counterparty with another one's VAT number")
        void shouldReturn409ForDuplicateCounterparty() {
            ResponseEntity<ApiErrorResponse> response = handler.handleDuplicateCounterparty(
                    new DuplicateCounterpartyException("Esiste già «Ferri» con questa partita IVA."));

            assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
            assertEquals("Esiste già «Ferri» con questa partita IVA.", response.getBody().message());
        }

        @Test
        @DisplayName("Should return 422 with its message for a file refused as dangerous")
        void shouldReturn422ForUnsafeFile() {
            ResponseEntity<ApiErrorResponse> response =
                    handler.handleUnsafeFile(new UnsafeFileException("Il file è stato rifiutato dall'antivirus"));

            assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, response.getStatusCode());
            assertEquals("Il file è stato rifiutato dall'antivirus", response.getBody().message());
        }

        @Test
        @DisplayName("Should return 503 without internal detail when the antivirus gives no answer")
        void shouldReturn503WhenMalwareScanUnavailable() {
            ResponseEntity<ApiErrorResponse> response = handler.handleMalwareScanUnavailable(
                    new MalwareScanUnavailableException("clamd unreachable: ConnectException", null));

            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
            assertEquals("Analisi antivirus non disponibile: riprova tra qualche minuto", response.getBody().message());
        }

        @Test
        @DisplayName("Should return 503 when no OCR slot came free, asking to try again")
        void shouldReturn503WhenOcrBusy() {
            ResponseEntity<ApiErrorResponse> response = handler.handleOcrBusy(new OcrBusyException());

            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
            assertEquals("Lettura del documento occupata: riprova tra qualche minuto", response.getBody().message());
        }

        @Test
        @DisplayName("Should return 409 for an IBAN mismatch")
        void shouldReturn409ForIbanMismatch() {
            ResponseEntity<ApiErrorResponse> response =
                    handler.handleIbanMismatch(new IbanMismatchException("IBAN non verificato"));

            assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
            assertEquals("IBAN non verificato", response.getBody().message());
        }

        @Test
        @DisplayName("Should return 409 when a subscription tier limit is reached")
        void shouldReturn409ForTierLimit() {
            ResponseEntity<ApiErrorResponse> response = handler.handleTierLimitExceeded(
                    new TierLimitExceededException("Limite del piano FREE raggiunto"));

            assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
            assertEquals("Limite del piano FREE raggiunto", response.getBody().message());
        }

        @Test
        @DisplayName("Should keep a ResponseStatusException's own status and reason")
        void shouldKeepResponseStatusAndReason() {
            ResponseEntity<ApiErrorResponse> response = handler.handleResponseStatus(
                    new org.springframework.web.server.ResponseStatusException(
                            HttpStatus.SERVICE_UNAVAILABLE, "Pagamenti non configurati"));

            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
            assertEquals("Pagamenti non configurati", response.getBody().message());
        }

        @Test
        @DisplayName("Should fall back to the status reason phrase when a ResponseStatusException has no reason")
        void shouldFallBackToReasonPhrase() {
            ResponseEntity<ApiErrorResponse> response = handler.handleResponseStatus(
                    new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND));

            assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
            assertEquals("Not Found", response.getBody().message());
        }
    }

    @Nested
    @DisplayName("Exceptions no other handler names (OWASP API8)")
    class UnexpectedHandlers {

        private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

        @Test
        @DisplayName("Should answer an unknown path 404")
        void shouldKeep404ForUnknownPath() {
            ResponseEntity<ApiErrorResponse> response = handler.handleUnexpected(
                    new org.springframework.web.servlet.resource.NoResourceFoundException(
                            org.springframework.http.HttpMethod.GET, "/nonexistent", "nonexistent"));

            assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
            assertEquals("Risorsa non trovata", response.getBody().message());
        }

        @Test
        @DisplayName("Should answer an unsupported method 405, listing the allowed ones")
        void shouldKeep405WithAllowHeader() {
            ResponseEntity<ApiErrorResponse> response = handler.handleUnexpected(
                    new org.springframework.web.HttpRequestMethodNotSupportedException(
                            "DELETE", java.util.List.of("GET", "POST")));

            assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response.getStatusCode());
            assertEquals("Metodo non consentito", response.getBody().message());
            assertEquals(java.util.Set.of(org.springframework.http.HttpMethod.GET, org.springframework.http.HttpMethod.POST),
                    response.getHeaders().getAllow());
        }

        @Test
        @DisplayName("Should answer a too large upload 413")
        void shouldKeep413ForLargeUpload() {
            ResponseEntity<ApiErrorResponse> response = handler.handleUnexpected(
                    new org.springframework.web.multipart.MaxUploadSizeExceededException(10L));

            assertEquals(HttpStatus.CONTENT_TOO_LARGE, response.getStatusCode());
            assertEquals("File troppo grande", response.getBody().message());
        }

        @Test
        @DisplayName("Should answer 406 without a body the client could not accept")
        void shouldAnswer406WithoutBody() {
            ResponseEntity<ApiErrorResponse> response = handler.handleUnexpected(
                    new org.springframework.web.HttpMediaTypeNotAcceptableException(java.util.List.of()));

            assertEquals(HttpStatus.NOT_ACCEPTABLE, response.getStatusCode());
            assertEquals(null, response.getBody());
        }

        @Test
        @DisplayName("Should answer nothing when the client has gone away")
        void shouldAnswerNothingToAGoneClient() {
            ResponseEntity<ApiErrorResponse> response = handler.handleUnexpected(
                    new org.springframework.web.context.request.async.AsyncRequestNotUsableException("gone"));

            assertEquals(null, response);
        }

        @Test
        @DisplayName("Should answer any other exception 500 without its detail")
        void shouldHideDetailOfAServerBug() {
            ResponseEntity<ApiErrorResponse> response = handler.handleUnexpected(
                    new IllegalStateException("secret internal detail"));

            assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
            assertEquals(GlobalExceptionHandler.INTERNAL_ERROR, response.getBody().message());
        }
    }

    @org.junit.jupiter.api.Test
    @DisplayName("an unknown role is a 404 with its message")
    void roleNotFound() {
        ResponseEntity<ApiErrorResponse> response =
                new GlobalExceptionHandler().handleRoleNotFound(new RoleNotFoundException("Ruolo non trovato"));

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals("Ruolo non trovato", response.getBody().message());
    }

    @org.junit.jupiter.api.Test
    @DisplayName("Spring's other statuses keep their code, with a fixed message: 'not valid' for 4xx, 'internal' for 5xx")
    void otherSpringStatuses() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiErrorResponse> conflict =
                handler.handleUnexpected(new org.springframework.web.ErrorResponseException(HttpStatus.CONFLICT));
        ResponseEntity<ApiErrorResponse> unavailable =
                handler.handleUnexpected(new org.springframework.web.ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE));

        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        assertEquals("Richiesta non valida", conflict.getBody().message());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, unavailable.getStatusCode());
        assertEquals("Errore interno del server", unavailable.getBody().message());
    }

    @org.junit.jupiter.api.Test
    @DisplayName("a change from an out-of-date copy is a 409 with the sentence the user reads")
    void staleData() {
        ResponseEntity<ApiErrorResponse> response = new GlobalExceptionHandler().handleStaleData(new StaleDataException());

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals(StaleDataException.MESSAGE, response.getBody().message());
    }

    @org.junit.jupiter.api.Test
    @DisplayName("a database's 'null not allowed' in any wording is a missing field, 400")
    void nullNotAllowed() {
        ResponseEntity<ApiErrorResponse> response = new GlobalExceptionHandler().handleDataIntegrityViolation(
                new org.springframework.dao.DataIntegrityViolationException("x",
                        new IllegalStateException("Value NULL not allowed")));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("Manca un campo obbligatorio", response.getBody().message());
    }

    @org.junit.jupiter.api.Test
    @DisplayName("our own message reaches the client only when there is one; no stack trace counts as not ours")
    void ownMessageEdges() {
        IllegalStateException ownWithoutText = new IllegalStateException();
        ownWithoutText.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("com.donatodev.bcm_backend.service.X", "m", "X.java", 1)});
        IllegalStateException ownBlank = new IllegalStateException("  ");
        ownBlank.setStackTrace(ownWithoutText.getStackTrace());
        IllegalStateException noTrace = new IllegalStateException("Testo");
        noTrace.setStackTrace(new StackTraceElement[0]);

        org.assertj.core.api.Assertions.assertThat(GlobalExceptionHandler.ownMessage(ownWithoutText)).isEmpty();
        org.assertj.core.api.Assertions.assertThat(GlobalExceptionHandler.ownMessage(ownBlank)).isEmpty();
        org.assertj.core.api.Assertions.assertThat(GlobalExceptionHandler.ownMessage(noTrace)).isEmpty();
    }

    @org.junit.jupiter.api.Test
    @DisplayName("an invalid parameter is named when Spring knows its name, and said generically when not")
    void parameterValidation() {
        org.springframework.core.MethodParameter named = mock(org.springframework.core.MethodParameter.class);
        when(named.getParameterName()).thenReturn("year");
        org.springframework.validation.method.ParameterValidationResult result =
                mock(org.springframework.validation.method.ParameterValidationResult.class);
        when(result.getMethodParameter()).thenReturn(named);
        org.springframework.web.method.annotation.HandlerMethodValidationException withName =
                mock(org.springframework.web.method.annotation.HandlerMethodValidationException.class);
        when(withName.getParameterValidationResults()).thenReturn(java.util.List.of(result));
        org.springframework.web.method.annotation.HandlerMethodValidationException without =
                mock(org.springframework.web.method.annotation.HandlerMethodValidationException.class);
        when(without.getParameterValidationResults()).thenReturn(java.util.List.of());

        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        assertEquals("Parametro non valido: year", handler.handleParameterValidation(withName).getBody().message());
        assertEquals("Parametro non valido", handler.handleParameterValidation(without).getBody().message());
    }
}
