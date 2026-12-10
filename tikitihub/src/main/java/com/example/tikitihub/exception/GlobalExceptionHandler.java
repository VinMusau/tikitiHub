package com.example.tikitihub.exception;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(ResourceNotFoundException ex) {
        return build(HttpStatus.NOT_FOUND, ex.getMessage(), "ResourceNotFoundException");
    }

    @ExceptionHandler(BusinessRuleException.class)
    public ResponseEntity<Map<String, Object>> handleBusinessRule(BusinessRuleException ex) {
        return build(HttpStatus.BAD_REQUEST, ex.getMessage(), "BusinessRuleException");
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Map<String, Object>> handleUnauthorized(UnauthorizedException ex) {
        return build(HttpStatus.UNAUTHORIZED, ex.getMessage(), "UnauthorizedException");
    }
    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<Map<String, Object>> handleForbidden(ForbiddenException ex) {
        return build(HttpStatus.FORBIDDEN, ex.getMessage(), "ForbiddenException");
    }

    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<Map<String, Object>> handleTooManyRequests(TooManyRequestsException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(ex.getRetryAfterSeconds()))
                .body(Map.of(
                        "timestamp", LocalDateTime.now().toString(),
                        "status", 429,
                        "error", ex.getMessage(),
                        "type", "TooManyRequests"
                ));
    }

    /**
     * Daraja is down or refused the request. The customer is told they haven't been charged and, if the push may
     * still reach their phone, not to enter their PIN: a payment we have no record of would need a manual refund.
     */
    @ExceptionHandler(MpesaUnavailableException.class)
    public ResponseEntity<Map<String, Object>> handleMpesaUnavailable(MpesaUnavailableException ex) {
        log.warn("M-Pesa unavailable (pushMayHaveBeenSent={}): {}", ex.pushMayHaveBeenSent(), ex.getMessage(), ex);
        String message = ex.pushMayHaveBeenSent()
                ? "M-Pesa didn't confirm your payment request, and you have not been charged. If an M-Pesa prompt "
                        + "still appears on your phone, don't enter your PIN. Please try again in a few minutes."
                : "We couldn't reach M-Pesa to start your payment, so you have not been charged. "
                        + "Please try again in a few minutes.";
        return build(HttpStatus.SERVICE_UNAVAILABLE, message, "PaymentProviderUnavailable");
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthException(AuthenticationException ex) {
        return build(HttpStatus.UNAUTHORIZED, "Invalid email or password", "AuthenticationException");
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new java.util.HashMap<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(fe.getField(), fe.getDefaultMessage());
        }
        return ResponseEntity.badRequest().body(Map.of(
                "timestamp", LocalDateTime.now().toString(),
                "status", 400,
                "error", "Validation failed",
                "type", "MethodArgumentNotValidException",
                "fields", fieldErrors
        ));
    }

    // Parser messages name internal classes and echo input; the client only needs to know it was malformed.
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadable(HttpMessageNotReadableException ex) {
        log.debug("Unreadable request body: {}", ex.getMessage());
        return build(HttpStatus.BAD_REQUEST, "Malformed request body", "BadRequest");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return build(HttpStatus.BAD_REQUEST, "Invalid value for '" + ex.getName() + "'", "BadRequest");
    }

    /**
     * Catch-all. Framework errors that already carry an HTTP status (unknown route, wrong method,
     * missing parameter, ...) keep it. Anything else is a genuine server failure: the full exception is
     * logged with a reference id, and the client gets only a generic message plus that reference —
     * never the exception message, which can contain SQL, table names or user data.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception ex) {
        if (ex instanceof ErrorResponse errorResponse) {
            HttpStatusCode code = errorResponse.getStatusCode();
            HttpStatus status = HttpStatus.resolve(code.value());
            String reason = status != null ? status.getReasonPhrase() : "Request failed";
            log.debug("Request failed with {}: {}", code.value(), ex.getMessage());
            return ResponseEntity.status(code).body(Map.of(
                    "timestamp", LocalDateTime.now().toString(),
                    "status", code.value(),
                    "error", reason,
                    "type", "RequestError"
            ));
        }

        String reference = UUID.randomUUID().toString();
        log.error("Unhandled exception [reference={}]", reference, ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "timestamp", LocalDateTime.now().toString(),
                "status", 500,
                "error", "Something went wrong on our side. Please try again.",
                "type", "InternalError",
                "reference", reference
        ));
    }

    private ResponseEntity<Map<String, Object>> build(HttpStatus status, String message, String type) {
        return ResponseEntity.status(status).body(Map.of(
                "timestamp", LocalDateTime.now().toString(),
                "status", status.value(),
                "error", message != null ? message : type,
                "type", type
        ));
    }
}