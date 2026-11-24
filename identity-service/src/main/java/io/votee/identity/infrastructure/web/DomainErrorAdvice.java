package io.votee.identity.infrastructure.web;

import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.EmailTakenException;
import io.votee.identity.domain.exception.InvalidCredentialsException;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.exception.InvalidRefreshTokenException;
import io.votee.platform.web.ApiExceptionHandler;

/** Domain exceptions → the shared error format. Codes are part of the API contract (docs/api.md). */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class DomainErrorAdvice {
    @ExceptionHandler(InvalidInputException.class)
    ResponseEntity<Map<String, Object>> invalid(InvalidInputException e) {
        return ApiExceptionHandler.body(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage());
    }

    @ExceptionHandler(EmailTakenException.class)
    ResponseEntity<Map<String, Object>> emailTaken(EmailTakenException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "EMAIL_TAKEN", e.getMessage());
    }

    @ExceptionHandler(InvalidCredentialsException.class)
    ResponseEntity<Map<String, Object>> credentials(InvalidCredentialsException e) {
        return ApiExceptionHandler.body(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", e.getMessage());
    }

    @ExceptionHandler(InvalidRefreshTokenException.class)
    ResponseEntity<Map<String, Object>> refresh(InvalidRefreshTokenException e) {
        return ApiExceptionHandler.body(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", e.getMessage());
    }

    @ExceptionHandler(AccountNotFoundException.class)
    ResponseEntity<Map<String, Object>> notFound(AccountNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }
}
