package io.votee.payment.infrastructure.web;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.votee.payment.domain.exception.AdminRequiredException;
import io.votee.payment.domain.exception.CampaignClosedException;
import io.votee.payment.domain.exception.DebtNotFoundException;
import io.votee.payment.domain.exception.GrantPendingException;
import io.votee.payment.domain.exception.InvalidInputException;
import io.votee.payment.domain.exception.InvalidOrderStateException;
import io.votee.payment.domain.exception.InvalidSignatureException;
import io.votee.payment.domain.exception.OrderNotFoundException;
import io.votee.payment.domain.exception.PackageNotFoundException;
import io.votee.payment.domain.exception.PackageUnavailableException;
import io.votee.payment.domain.exception.ProviderUnavailableException;
import io.votee.payment.domain.exception.PurchaseBlockedException;
import io.votee.payment.domain.exception.UnknownProviderException;
import io.votee.platform.web.ApiExceptionHandler;

/** Domain exceptions → the shared error format. Codes are part of the API contract (docs/api.md). */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class DomainErrorAdvice {
    @ExceptionHandler(InvalidInputException.class)
    ResponseEntity<Map<String, Object>> invalid(InvalidInputException e) {
        return ApiExceptionHandler.body(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage());
    }

    @ExceptionHandler(InvalidSignatureException.class)
    ResponseEntity<Map<String, Object>> signature(InvalidSignatureException e) {
        return ApiExceptionHandler.body(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", e.getMessage());
    }

    @ExceptionHandler(OrderNotFoundException.class)
    ResponseEntity<Map<String, Object>> orderNotFound(OrderNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler(DebtNotFoundException.class)
    ResponseEntity<Map<String, Object>> debtNotFound(DebtNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "DEBT_NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler(PackageNotFoundException.class)
    ResponseEntity<Map<String, Object>> packageNotFound(PackageNotFoundException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "PACKAGE_NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler(UnknownProviderException.class)
    ResponseEntity<Map<String, Object>> unknownProvider(UnknownProviderException e) {
        return ApiExceptionHandler.body(HttpStatus.NOT_FOUND, "UNKNOWN_PROVIDER", e.getMessage());
    }

    @ExceptionHandler(ProviderUnavailableException.class)
    ResponseEntity<Map<String, Object>> providerUnavailable(ProviderUnavailableException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "PROVIDER_UNAVAILABLE", e.getMessage());
    }

    @ExceptionHandler(AdminRequiredException.class)
    ResponseEntity<Map<String, Object>> adminRequired(AdminRequiredException e) {
        return ApiExceptionHandler.body(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED", e.getMessage());
    }

    @ExceptionHandler(PackageUnavailableException.class)
    ResponseEntity<Map<String, Object>> unavailable(PackageUnavailableException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "PACKAGE_UNAVAILABLE", e.getMessage());
    }

    @ExceptionHandler(CampaignClosedException.class)
    ResponseEntity<Map<String, Object>> closed(CampaignClosedException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "CAMPAIGN_CLOSED", e.getMessage());
    }

    @ExceptionHandler(InvalidOrderStateException.class)
    ResponseEntity<Map<String, Object>> state(InvalidOrderStateException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "INVALID_STATE", e.getMessage());
    }

    @ExceptionHandler(GrantPendingException.class)
    ResponseEntity<Map<String, Object>> grantPending(GrantPendingException e) {
        return ApiExceptionHandler.body(HttpStatus.CONFLICT, "GRANT_PENDING", e.getMessage());
    }

    /** Names the debt, so a client can offer to settle it. */
    @ExceptionHandler(PurchaseBlockedException.class)
    ResponseEntity<Map<String, Object>> blocked(PurchaseBlockedException e) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "PURCHASE_BLOCKED");
        error.put("message", e.getMessage());
        error.put("debt_id", e.debtId());
        error.put("amount", e.amount());
        error.put("currency", e.currency());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error));
    }
}
