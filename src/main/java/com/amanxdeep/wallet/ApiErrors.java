package com.amanxdeep.wallet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiErrors extends ResponseEntityExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    record ErrorBody(String error) {}

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String message = switch (ex) {
            case ResponseStatusException failure -> failure.getReason();
            case HttpMessageNotReadableException ignored ->
                    "Invalid JSON. Supply all required fields as whole numbers.";
            default -> HttpStatus.valueOf(status.value()).getReasonPhrase();
        };
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody(message));
    }

    @ExceptionHandler(TransientDataAccessException.class)
    ResponseEntity<ErrorBody> databaseBusy() {
        return ResponseEntity.status(503).body(new ErrorBody("Database busy. Try again."));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> unexpected(Exception ex) {
        log.error("Unexpected wallet failure", ex);
        return ResponseEntity.internalServerError().body(new ErrorBody("Internal server error"));
    }
}
