package io.votee.credit.infrastructure.web;

import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.votee.credit.domain.exception.GrantNotFoundException;
import io.votee.credit.domain.exception.InsufficientCreditException;
import io.votee.credit.domain.exception.InvalidInputException;
import io.votee.credit.domain.exception.PaymentReferenceReusedException;
import io.votee.credit.domain.exception.ReservationKeyReusedException;
import io.votee.platform.web.ApiExceptionHandler;

/** Domain exceptions → the shared error format. Codes are part of the API contract (docs/api.md). */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class DomainErrorAdvice {
    @ExceptionHandler(InvalidInputException.class)
    ResponseEntity<Map<String, Object>> invalid(InvalidInputException e) {
        return ApiExceptionHandler.body(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage());
    }

    @ExceptionHandler(InsufficientCreditException.class)
    ResponseEntity<Map<String, Object>> insufficient(InsufficientCreditException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "INSUFFICIENT_CREDIT", e.getMessage());
    }

    @ExceptionHandler(ReservationKeyReusedException.class)
    ResponseEntity<Map<String, Object>> keyReused(ReservationKeyReusedException e) {
        return ApiExceptionHandler.body(HttpStatus.UNPROCESSABLE_CONTENT, "RESERVATION_KEY_REUSED", e.getMessage());
    }

    @ExceptionHandler(PaymentReferenceReusedException.class)
    ResponseEntity<Map<String, Object>> paymentReused(PaymentReferenceReusedException e) {
        return ApiExceptionHandler.body(HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT_REFERENCE_REUSED", e.getMessage());
    }

    @ExceptionHandler(GrantNotFoundException.class)
    ResponseEntity<Map<String, Object>> grantNotFound(GrantNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "GRANT_NOT_FOUND", e.getMessage());
    }
}
