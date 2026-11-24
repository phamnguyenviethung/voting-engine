package io.votee.campaign.infrastructure.web;

import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.votee.campaign.domain.exception.CampaignNotFoundException;
import io.votee.campaign.domain.exception.InvalidInputException;
import io.votee.campaign.domain.exception.LifecycleException;
import io.votee.campaign.domain.exception.PackageNotFoundException;
import io.votee.platform.web.ApiExceptionHandler;

/** Domain exceptions → shared error format: bad input 400, unknown campaign 404, disallowed state change 409. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class DomainErrorAdvice {
    @ExceptionHandler(InvalidInputException.class)
    ResponseEntity<Map<String, Object>> invalid(InvalidInputException e) {
        return ApiExceptionHandler.body(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage());
    }

    @ExceptionHandler(LifecycleException.class)
    ResponseEntity<Map<String, Object>> lifecycle(LifecycleException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "INVALID_STATE", e.getMessage());
    }

    @ExceptionHandler(PackageNotFoundException.class)
    ResponseEntity<Map<String, Object>> packageNotFound(PackageNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler(CampaignNotFoundException.class)
    ResponseEntity<Map<String, Object>> notFound(CampaignNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }
}
