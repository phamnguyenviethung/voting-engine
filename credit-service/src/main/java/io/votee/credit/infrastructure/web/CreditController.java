package io.votee.credit.infrastructure.web;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import io.votee.credit.application.CreditQueryService;
import io.votee.credit.application.GrantCreditService;
import io.votee.credit.application.ReserveCreditService;
import io.votee.credit.infrastructure.web.CreditResponses.AccountResponse;
import io.votee.credit.infrastructure.web.CreditResponses.LedgerEntryResponse;
import io.votee.credit.infrastructure.web.CreditResponses.ReservationResponse;
import io.votee.platform.web.ApiException;

/**
 * Account API and the internal reservation API used by Voting Core. /internal/** must only be
 * reachable from inside the deployment network.
 */
@RestController
class CreditController {
    private final GrantCreditService grants;
    private final ReserveCreditService reservations;
    private final CreditQueryService queries;

    CreditController(GrantCreditService grants, ReserveCreditService reservations, CreditQueryService queries) {
        this.grants = grants;
        this.reservations = reservations;
        this.queries = queries;
    }

    record GrantRequest(@Positive long amount, @NotBlank String paymentReference) {}

    record ReserveRequest(@NotNull UUID reservationKey, @NotBlank String accountId, @Positive long amount, long ttlSeconds) {}

    @PostMapping("/v1/accounts/{accountId}/grants")
    AccountResponse grant(@PathVariable String accountId, @Valid @RequestBody GrantRequest req) {
        return AccountResponse.of(grants.grant(accountId, req.amount(), req.paymentReference()));
    }

    @GetMapping("/v1/accounts/{accountId}")
    AccountResponse account(@PathVariable String accountId) {
        return queries.account(accountId).map(AccountResponse::of)
                .orElseThrow(() -> ApiException.notFound("account " + accountId));
    }

    @GetMapping("/v1/accounts/{accountId}/ledger")
    List<LedgerEntryResponse> ledger(@PathVariable String accountId) {
        return queries.ledger(accountId).stream().map(LedgerEntryResponse::of).toList();
    }

    @PostMapping("/internal/v1/reservations")
    ResponseEntity<ReservationResponse> reserve(@Valid @RequestBody ReserveRequest req) {
        var result = reservations.reserve(req.reservationKey(), req.accountId(), req.amount(), req.ttlSeconds());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(ReservationResponse.of(result.reservation(), result.created()));
    }

    @GetMapping("/internal/v1/reservations/{id}")
    ReservationResponse reservation(@PathVariable UUID id) {
        return queries.reservation(id).map(r -> ReservationResponse.of(r, false))
                .orElseThrow(() -> ApiException.notFound("reservation " + id));
    }
}
