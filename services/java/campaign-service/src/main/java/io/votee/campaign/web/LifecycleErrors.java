package io.votee.campaign.web;

import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.votee.campaign.domain.InvalidInputException;
import io.votee.campaign.domain.LifecycleException;
import io.votee.platform.web.ApiExceptionHandler;

/** Domain exceptions → shared error format: bad input 400, disallowed state change 409. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class LifecycleErrors {
    @ExceptionHandler(InvalidInputException.class)
    ResponseEntity<Map<String, Object>> invalid(InvalidInputException e) {
        return ApiExceptionHandler.body(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage());
    }

    @ExceptionHandler(LifecycleException.class)
    ResponseEntity<Map<String, Object>> lifecycle(LifecycleException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "INVALID_STATE", e.getMessage());
    }
}
