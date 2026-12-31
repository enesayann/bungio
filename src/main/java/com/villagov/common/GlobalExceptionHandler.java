package com.villagov.common;

import java.net.URI;
import java.time.Instant;
import java.util.Locale;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApiException(ApiException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
        pd.setTitle(ex.getCode());
        pd.setType(URI.create("https://villagov.local/errors/" + ex.getCode().toLowerCase(Locale.ROOT)));
        pd.setProperty("code", ex.getCode());
        pd.setProperty("timestamp", Instant.now().toString());
        HttpHeaders headers = new HttpHeaders();
        if (ex.getRetryAfterSeconds() != null) {
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()));
        }
        return ResponseEntity.status(ex.getStatus()).headers(headers).body(pd);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .findFirst()
                .orElse("Validation failed");
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, detail);
        pd.setTitle("VALIDATION_ERROR");
        pd.setProperty("code", "VALIDATION_ERROR");
        pd.setProperty("timestamp", Instant.now().toString());
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(pd);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ProblemDetail> handleMissingHeader(MissingRequestHeaderException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Missing required header: " + ex.getHeaderName());
        pd.setTitle("MISSING_HEADER");
        pd.setProperty("code", "MISSING_HEADER");
        pd.setProperty("timestamp", Instant.now().toString());
        return ResponseEntity.badRequest().body(pd);
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> handleDataAccess(DataAccessException ex) {
        String sqlState = extractSqlState(ex);
        if ("23P01".equals(sqlState)) {
            return handleApiException(new ApiException(
                    HttpStatus.CONFLICT,
                    "DATE_RANGE_UNAVAILABLE",
                    "Requested dates overlap an existing active reservation or hold."));
        }
        if ("23505".equals(sqlState)) {
            return handleApiException(new ApiException(
                    HttpStatus.CONFLICT,
                    "DUPLICATE_RESOURCE",
                    "A conflicting unique record already exists."));
        }
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Database operation failed.");
        pd.setTitle("DATABASE_ERROR");
        pd.setProperty("code", "DATABASE_ERROR");
        pd.setProperty("timestamp", Instant.now().toString());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(pd);
    }

    public static String extractSqlState(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof java.sql.SQLException sqlEx && sqlEx.getSQLState() != null) {
                return sqlEx.getSQLState();
            }
            cur = cur.getCause();
        }
        return null;
    }

    public static String extractConstraintName(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof java.sql.SQLException sqlEx) {
                try {
                    java.lang.reflect.Method getSem = sqlEx.getClass().getMethod("getServerErrorMessage");
                    Object sem = getSem.invoke(sqlEx);
                    if (sem != null) {
                        java.lang.reflect.Method getConstraint = sem.getClass().getMethod("getConstraint");
                        Object constraint = getConstraint.invoke(sem);
                        if (constraint instanceof String name && !name.isBlank()) {
                            return name;
                        }
                    }
                } catch (ReflectiveOperationException ignored) {
                    // Non-PostgreSQL SQLException; fall back to message text below
                }
                String msg = sqlEx.getMessage();
                if (msg != null && !msg.isBlank()) {
                    return msg;
                }
            }
            cur = cur.getCause();
        }
        return null;
    }
}
