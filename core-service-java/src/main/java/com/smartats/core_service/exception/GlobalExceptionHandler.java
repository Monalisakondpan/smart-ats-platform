package com.smartats.core_service.exception;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Map;

/**
 * Turns errors into clean JSON: {"error": "message"}.
 * Unknown errors are NOT caught here, so internal details never leak to the browser.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 429 (login locked) and 503 (busy): more specific than ApiException, so Spring picks this. */
    @ExceptionHandler(RetryLaterException.class)
    public ResponseEntity<Map<String, String>> handleRetryLater(RetryLaterException ex) {
        return ResponseEntity.status(ex.getStatus())
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, String>> handleApi(ApiException ex) {
        return ResponseEntity.status(ex.getStatus()).body(Map.of("error", ex.getMessage()));
    }

    /**
     * ?page=abc, or /applications/xyz: a clear 400 in our usual shape.
     * The bad value itself is not echoed back, only the parameter's name.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, String>> handleBadParameter(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "Invalid value for " + ex.getName() + "."));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> handleTooBig(MaxUploadSizeExceededException ex) {
        // 413. CONTENT_TOO_LARGE is the current name (PAYLOAD_TOO_LARGE is deprecated since Spring 7).
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(Map.of("error", "Resume is larger than 10MB."));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, String>> handleConflict(DataIntegrityViolationException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "Request conflicts with existing data (duplicate or invalid reference)."));
    }
}
