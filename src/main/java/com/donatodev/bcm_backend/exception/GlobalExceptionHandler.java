/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.exception;

import java.time.LocalDateTime;
import java.time.ZoneId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.server.ResponseStatusException;

import com.donatodev.bcm_backend.security.PublicDemoGuard;
import com.donatodev.bcm_backend.security.SecurityEvents;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Global exception handler for the entire application.
 * <p>
 * This class intercepts and handles exceptions thrown during request processing,
 * returning a consistent and structured JSON error response via {@link ApiErrorResponse}.
 */
// One place maps every exception to its status and message, so no endpoint answers
// differently: by design it knows each exception type of the application.
@SuppressWarnings("java:S6539")
@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    static final String INTERNAL_ERROR = "Errore interno del server";
    static final String INVALID_REQUEST = "Richiesta non valida";
    private static final String OWN_PACKAGE = "com.donatodev.";

    private SecurityEvents securityEvents;

    /** Optional so the handler can still be built on its own in unit tests. */
    @Autowired(required = false)
    void setSecurityEvents(SecurityEvents securityEvents) {
        this.securityEvents = securityEvents;
    }

    /**
     * Handles cases where a contract is not found.
     */
    @ExceptionHandler(ContractNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleContractNotFound(ContractNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a manager is not found.
     */
    @ExceptionHandler(ManagerNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleManagerNotFound(ManagerNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a business area is not found.
     */
    @ExceptionHandler(BusinessAreaNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleBusinessAreaNotFound(BusinessAreaNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a counterparty is not found.
     */
    @ExceptionHandler(CounterpartyNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleCounterpartyNotFound(CounterpartyNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a financial type is not found.
     */
    @ExceptionHandler(FinancialTypeNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleFinancialTypeNotFound(FinancialTypeNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a financial value is not found.
     */
    @ExceptionHandler(FinancialValueNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleFinancialValueNotFound(FinancialValueNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a budget is not found.
     */
    @ExceptionHandler(BudgetNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleBudgetNotFound(BudgetNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a user is not found.
     */
    @ExceptionHandler(UserNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleUserNotFound(UserNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a role is not found.
     */
    @ExceptionHandler(RoleNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleRoleNotFound(RoleNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles cases where a contract history record is not found.
     */
    @ExceptionHandler(ContractHistoryNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleContractHistoryNotFound(ContractHistoryNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /**
     * Handles validation errors thrown when using {@code @Valid}.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidationException(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors()
                .stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .findFirst()
                .orElse("Errore di validazione");

        return buildErrorResponse(HttpStatus.BAD_REQUEST, message);
    }
    
    @ExceptionHandler(RefreshTokenException.class)
    public ResponseEntity<ApiErrorResponse> handleRefreshTokenException(RefreshTokenException ex) {
        return buildErrorResponse(HttpStatus.UNAUTHORIZED, ex.getMessage());
    }

    @ExceptionHandler(OrganizationNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleOrganizationNotFound(OrganizationNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(NotificationNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNotificationNotFound(NotificationNotFoundException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    /** An AI endpoint switched off on this server (see ExperimentalAiGate). */
    @ExceptionHandler(FeatureNotAvailableException.class)
    public ResponseEntity<ApiErrorResponse> handleFeatureNotAvailable(FeatureNotAvailableException ex) {
        return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(SemanticSearchUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleSemanticSearchUnavailable(SemanticSearchUnavailableException ex) {
        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, "Ricerca semantica temporaneamente non disponibile");
    }

    /** Both OCR slots stayed busy: the scan was not read, and can be asked for again. */
    @ExceptionHandler(OcrBusyException.class)
    public ResponseEntity<ApiErrorResponse> handleOcrBusy(OcrBusyException ex) {
        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }

    /** An uploaded file refused as dangerous: recognised by the antivirus, or a PDF with active content. */
    @ExceptionHandler(UnsafeFileException.class)
    public ResponseEntity<ApiErrorResponse> handleUnsafeFile(UnsafeFileException ex) {
        return buildErrorResponse(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
    }

    /** The antivirus gave no answer: the upload is refused, never stored unscanned. */
    @ExceptionHandler(MalwareScanUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleMalwareScanUnavailable(MalwareScanUnavailableException ex) {
        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE,
                "Analisi antivirus non disponibile: riprova tra qualche minuto");
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiErrorResponse> handleAuthenticationException(AuthenticationException ex) {
        return buildErrorResponse(HttpStatus.UNAUTHORIZED, ownMessage(ex)
                .map(message -> "Non autorizzato: " + message)
                .orElse("Non autorizzato"));
    }

    /** An operation that asks for the password again first (ReauthenticationService): 428, for the frontend to ask. */
    @ExceptionHandler(ReauthenticationRequiredException.class)
    public ResponseEntity<ApiErrorResponse> handleReauthenticationRequired(ReauthenticationRequiredException ex) {
        return buildErrorResponse(HttpStatus.PRECONDITION_REQUIRED, ex.getMessage());
    }

    /** A per-user limit on a costly operation (OWASP API4). */
    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ApiErrorResponse> handleTooManyRequests(TooManyRequestsException ex) {
        return buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
    }

    /**
     * A role or account check refused the caller: {@code @PreAuthorize}, a
     * service guard, a wrong internal key. Recorded as a security event
     * (OWASP Authorization Cheat Sheet), except a public demo refusal, which
     * its guard has already recorded as such.
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiErrorResponse> handleAccessDeniedException(AccessDeniedException ex,
            HttpServletRequest request) {
        if (securityEvents != null && !(ex instanceof PublicDemoGuard.DemoBlockedException)) {
            securityEvents.accessDenied(request);
        }
        return buildErrorResponse(HttpStatus.FORBIDDEN, ownMessage(ex)
                .map(message -> "Accesso negato: " + message)
                .orElse("Accesso negato"));
    }

    /**
     * Handles cases where an uploaded invoice duplicates one already on file.
     */
    @ExceptionHandler(DuplicateInvoiceException.class)
    public ResponseEntity<ApiErrorResponse> handleDuplicateInvoice(DuplicateInvoiceException ex) {
        return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage());
    }

    /**
     * Handles a counterparty that would share its VAT number with another one
     * of the same organization.
     */
    @ExceptionHandler(DuplicateCounterpartyException.class)
    public ResponseEntity<ApiErrorResponse> handleDuplicateCounterparty(DuplicateCounterpartyException ex) {
        return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage());
    }

    /**
     * Handles cases where an invoice's supplier IBAN doesn't match the one
     * already verified for that counterparty.
     */
    @ExceptionHandler(IbanMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleIbanMismatch(IbanMismatchException ex) {
        return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage());
    }

    /**
     * A change made from an out-of-date copy (409): the version sent was not
     * the row's ({@link StaleDataException}), or two overlapping requests
     * changed the same row and JPA refused the second at its write
     * (optimistic locking, V61). The message never names the row or the table.
     */
    @ExceptionHandler({StaleDataException.class,
            org.springframework.dao.OptimisticLockingFailureException.class,
            jakarta.persistence.OptimisticLockException.class,
            // A deadlock or a lock wait timeout: MySQL gave up on this request
            // because another was changing the same rows; it rolled back whole.
            org.springframework.dao.PessimisticLockingFailureException.class})
    public ResponseEntity<ApiErrorResponse> handleStaleData(RuntimeException ex) {
        return buildErrorResponse(HttpStatus.CONFLICT, StaleDataException.MESSAGE);
    }

    @ExceptionHandler(OrganizationDeletionConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleOrganizationDeletionConflict(OrganizationDeletionConflictException ex) {
        return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage());
    }

    /**
     * Handles cases where an organization has reached the resource limit of
     * its current subscription tier.
     */
    @ExceptionHandler(TierLimitExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleTierLimitExceeded(TierLimitExceededException ex) {
        return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage());
    }

    /**
     * The database refused a row. Request DTOs bound every field first, so
     * this is the safety net for a path that skipped them (OWASP Input
     * Validation Cheat Sheet): a value too long or a missing required field
     * is the caller's input, 400; only a duplicate of a unique value is a
     * conflict, 409. Neither message names the column or the constraint.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        String cause = String.valueOf(ex.getMostSpecificCause().getMessage()).toLowerCase(java.util.Locale.ROOT);
        if (cause.contains("too long")) {
            return buildErrorResponse(HttpStatus.BAD_REQUEST, "Un valore supera la lunghezza consentita");
        }
        if (cause.contains("cannot be null") || cause.contains("not allowed for column")
                || cause.contains("null not allowed")) {
            return buildErrorResponse(HttpStatus.BAD_REQUEST, "Manca un campo obbligatorio");
        }
        // A CHECK constraint (V62): a value outside the limits the database enforces.
        if (cause.contains("check constraint")) {
            return buildErrorResponse(HttpStatus.BAD_REQUEST, "Un valore non rispetta i limiti consentiti");
        }
        return buildErrorResponse(HttpStatus.CONFLICT, "Conflitto: esiste già un record con lo stesso valore univoco");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleIllegalArgument(IllegalArgumentException ex) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, ownMessage(ex).orElse(INVALID_REQUEST));
    }

    /**
     * The exception's message, when it is ours to show: thrown by this
     * application's code, where messages are written for the user, in Italian.
     * One thrown by Spring, a library or the JDK describes internals instead
     * ("No enum constant com.donatodev...", "Access Denied", "Invalid UUID
     * string: ..."; OWASP Error Handling Cheat Sheet): the client gets a fixed
     * message and the log gets where it came from, never the text, which can
     * carry the caller's input.
     */
    static java.util.Optional<String> ownMessage(Throwable ex) {
        StackTraceElement[] trace = ex.getStackTrace();
        String origin = trace.length == 0 ? "unknown" : trace[0].getClassName();
        if (origin.startsWith(OWN_PACKAGE) && ex.getMessage() != null && !ex.getMessage().isBlank()) {
            return java.util.Optional.of(ex.getMessage());
        }
        logger.warn("Request refused by {} from {}: message withheld from the client",
                ex.getClass().getName(), origin);
        return java.util.Optional.empty();
    }

    /**
     * A path or query parameter of the wrong type, such as an identifier that is
     * not one ({@code /contracts/abc}). Answered here: left to Spring, the error
     * is forwarded to {@code /error}, which the security chain answers with 401.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleArgumentTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, "Parametro non valido: " + ex.getName());
    }

    /** A required query parameter left out; same reason as above for answering it here. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingParameter(MissingServletRequestParameterException ex) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, "Parametro obbligatorio mancante: " + ex.getParameterName());
    }

    /**
     * A query or path parameter outside its declared bounds ({@code @Size},
     * {@code @Pattern} on the controller method, OWASP ASVS 2.2.1): validated by
     * Spring itself, refused here with the parameter's name and never its value;
     * left to the catch-all below it would be a 500.
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiErrorResponse> handleParameterValidation(HandlerMethodValidationException ex) {
        String names = ex.getParameterValidationResults().stream()
                .map(result -> result.getMethodParameter().getParameterName())
                .filter(java.util.Objects::nonNull)
                .distinct()
                .collect(java.util.stream.Collectors.joining(", "));
        return buildErrorResponse(HttpStatus.BAD_REQUEST,
                names.isEmpty() ? "Parametro non valido" : "Parametro non valido: " + names);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleHttpMessageNotReadable(HttpMessageNotReadableException ex) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, "Corpo della richiesta malformato o illeggibile");
    }

    /**
     * An upload cut short or not well formed is the client's fault: 400, logged
     * as a warning (OWASP ZAP active scan, 2026-11-24). It was a 500 and an
     * ERROR line each, so a stream of broken uploads filled the log with false
     * alarms. A file over the limit keeps its own status (413), which
     * {@link org.springframework.web.multipart.MaxUploadSizeExceededException}
     * carries.
     */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiErrorResponse> handleMultipart(MultipartException ex) {
        if (ex instanceof ErrorResponse) {
            return handleUnexpected(ex);
        }
        logger.warn("Upload refused: malformed or interrupted multipart request");
        return buildErrorResponse(HttpStatus.BAD_REQUEST, MALFORMED_UPLOAD);
    }

    /**
     * Answers a {@link ResponseStatusException} directly, with its own status.
     * Left unhandled, Spring forwards it to {@code /error}, which the security
     * chain doesn't permit and which carries no JWT on that internal dispatch —
     * so every one of them (a 404, a 503, a 400) reached the client as a 401,
     * and the frontend treats any 401 as an expired session and logs out.
     * MockMvc never performs that error dispatch, which is why only a request
     * against the deployed app showed it.
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiErrorResponse> handleResponseStatus(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode().value());
        String message = ex.getReason() != null ? ex.getReason() : status.getReasonPhrase();
        return buildErrorResponse(status, message);
    }

    /**
     * Answers every exception no handler above names, so none reaches the
     * servlet container's error dispatch to {@code /error}: that dispatch carries
     * no JWT, the security chain answered it 401, and the frontend logs out on
     * any 401 — a server bug signed the user out (OWASP API8). Spring's own
     * exceptions keep the status they carry (unknown path 404, wrong method 405,
     * file too large 413...); anything else is a 500 whose detail goes to the
     * log only, never to the client.
     */
    static final String MALFORMED_UPLOAD = "Caricamento del file non valido o interrotto: riprova.";

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex) {
        if (ex instanceof AsyncRequestNotUsableException) {
            // The client went away (a download cut short): there is no one to answer.
            return null;
        }
        if (ex instanceof ErrorResponse errorResponse) {
            HttpStatus status = HttpStatus.valueOf(errorResponse.getStatusCode().value());
            if (status == HttpStatus.NOT_ACCEPTABLE) {
                // The client accepts no JSON: a JSON body could not be written.
                return ResponseEntity.status(status).headers(errorResponse.getHeaders()).build();
            }
            ApiErrorResponse body = new ApiErrorResponse(status.value(), clientMessage(status),
                    LocalDateTime.now(ZoneId.systemDefault()));
            return ResponseEntity.status(status).headers(errorResponse.getHeaders()).body(body);
        }
        logger.error("Unhandled exception", ex);
        return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR, INTERNAL_ERROR);
    }

    private static String clientMessage(HttpStatus status) {
        return switch (status) {
            case NOT_FOUND -> "Risorsa non trovata";
            case METHOD_NOT_ALLOWED -> "Metodo non consentito";
            case CONTENT_TOO_LARGE -> "File troppo grande";
            case UNSUPPORTED_MEDIA_TYPE -> "Formato della richiesta non supportato";
            default -> status.is5xxServerError() ? INTERNAL_ERROR : INVALID_REQUEST;
        };
    }

    /**
     * Builds a structured {@link ApiErrorResponse} with the given status and message.
     *
     * @param status  the HTTP status to return
     * @param message the message describing the error
     * @return a {@code ResponseEntity<ApiErrorResponse>} with proper status and body
     */
    private ResponseEntity<ApiErrorResponse> buildErrorResponse(HttpStatus status, String message) {
        ApiErrorResponse response = new ApiErrorResponse(
                status.value(),
                message,
                LocalDateTime.now(ZoneId.systemDefault())
        );
        return ResponseEntity.status(status).body(response);
    }
}
