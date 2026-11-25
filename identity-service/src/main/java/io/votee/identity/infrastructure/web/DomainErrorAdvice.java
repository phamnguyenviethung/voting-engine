package io.votee.identity.infrastructure.web;

import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.votee.identity.domain.exception.AccountNotFoundException;
import io.votee.identity.domain.exception.EmailDomainNotAllowedException;
import io.votee.identity.domain.exception.EmailNotVerifiedException;
import io.votee.identity.domain.exception.EmailTakenException;
import io.votee.identity.domain.exception.InvalidCredentialsException;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.exception.InvalidRefreshTokenException;
import io.votee.identity.domain.exception.InvalidVerificationCodeException;
import io.votee.identity.domain.exception.PhoneUnavailableException;
import io.votee.identity.domain.exception.VerificationRateLimitedException;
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

    @ExceptionHandler(EmailDomainNotAllowedException.class)
    ResponseEntity<Map<String, Object>> domainNotAllowed(EmailDomainNotAllowedException e) {
        return ApiExceptionHandler.body(HttpStatus.BAD_REQUEST, "EMAIL_DOMAIN_NOT_ALLOWED", e.getMessage());
    }

    @ExceptionHandler(EmailNotVerifiedException.class)
    ResponseEntity<Map<String, Object>> emailNotVerified(EmailNotVerifiedException e) {
        return ApiExceptionHandler.body(HttpStatus.FORBIDDEN, "EMAIL_NOT_VERIFIED", e.getMessage());
    }

    @ExceptionHandler(InvalidVerificationCodeException.class)
    ResponseEntity<Map<String, Object>> invalidCode(InvalidVerificationCodeException e) {
        return ApiExceptionHandler.body(HttpStatus.BAD_REQUEST, "INVALID_VERIFICATION_CODE", e.getMessage());
    }

    @ExceptionHandler(VerificationRateLimitedException.class)
    ResponseEntity<Map<String, Object>> rateLimited(VerificationRateLimitedException e) {
        long seconds = Math.max(1, e.retryAfter().toSeconds());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, Long.toString(seconds))
                .body(ApiExceptionHandler.body(HttpStatus.TOO_MANY_REQUESTS, "VERIFICATION_RATE_LIMITED", e.getMessage()).getBody());
    }

    @ExceptionHandler(PhoneUnavailableException.class)
    ResponseEntity<Map<String, Object>> phoneUnavailable(PhoneUnavailableException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "PHONE_UNAVAILABLE", e.getMessage());
    }

    @ExceptionHandler(AccountNotFoundException.class)
    ResponseEntity<Map<String, Object>> notFound(AccountNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }
}
