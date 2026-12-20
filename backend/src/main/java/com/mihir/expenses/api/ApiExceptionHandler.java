package com.mihir.expenses.api;

import com.mihir.expenses.importers.ImportException;
import java.time.DateTimeException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ImportException.class)
    ResponseEntity<Map<String, String>> importError(ImportException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Map<String, String>> db(DataAccessException e) {
        String m = String.valueOf(e.getMostSpecificCause().getMessage());
        // the SQLite BEFORE UPDATE / DELETE triggers raise these
        if (m.contains("read-only") || m.contains("cannot be deleted")) return ResponseEntity.unprocessableEntity().body(Map.of("error", m));
        if (m.contains("CHECK constraint")) return ResponseEntity.unprocessableEntity().body(Map.of("error", "Invalid value: " + m));
        log.error("database error", e);
        return ResponseEntity.internalServerError().body(Map.of("error", "Database error"));
    }

    /** A date the caller typed that is not a real date ("2026-02-30", "12/03/2026"). */
    @ExceptionHandler(DateTimeException.class)
    ResponseEntity<Map<String, String>> badDate(DateTimeException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "Invalid date (use YYYY-MM-DD)"));
    }

    /** "/api/x/abc" where a number is expected, or ?month=garbage on a typed parameter. */
    @ExceptionHandler(org.springframework.beans.TypeMismatchException.class)
    ResponseEntity<Map<String, String>> mismatch(org.springframework.beans.TypeMismatchException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "Invalid value for '" + e.getPropertyName() + "'"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "Request body is missing or not valid JSON"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String, String>> tooBig(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(413).body(Map.of("error", "File is too large (limit 20 MB)"));
    }

    /** Last resort: log the real cause, return a stable JSON body instead of a framework error page. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, String>> unexpected(Exception e) throws Exception {
        // let Spring's own mapping (404 for unknown URLs, 405, 415, ...) keep working
        if (e instanceof org.springframework.web.ErrorResponse) throw e;
        log.error("unexpected error", e);
        return ResponseEntity.internalServerError().body(Map.of("error", "Something went wrong. The details are in the server log."));
    }
}
