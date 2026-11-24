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
import io.votee.credit.application.RefundCreditService;
import io.votee.credit.application.ReserveCreditService;
import io.votee.credit.infrastructure.web.CreditResponses.AccountResponse;
import io.votee.credit.infrastructure.web.CreditResponses.LedgerEntryResponse;
import io.votee.credit.infrastructure.web.CreditResponses.RefundResponse;
import io.votee.credit.infrastructure.web.CreditResponses.ReservationResponse;
import io.votee.platform.web.ApiException;

/**
 * Account API and the internal reservation API used by Voting Core. /internal/** must only be
 * reachable from inside the deployment network.
 */
@RestController
class CreditController {
    private final GrantCreditService grants;
    private final RefundCreditService refunds;
    private final ReserveCreditService reservations;
    private final CreditQueryService queries;

    CreditController(GrantCreditService grants, RefundCreditService refunds, ReserveCreditService reservations,
                     CreditQueryService queries) {
        this.grants = grants;
        this.refunds = refunds;
        this.reservations = reservations;
        this.queries = queries;
    }

    record GrantRequest(@Positive long amount, @NotBlank String paymentReference) {}

    record ReserveRequest(@NotNull UUID reservationKey, @NotBlank String accountId, @NotNull UUID campaignId, @Positive long amount,
                          long ttlSeconds) {}

    record RefundRequest(@NotBlank String orderId) {}

    /** Interim: removed when payment-service delivers grants through PaymentConfirmed (ADR-0011, ADR-0012). */
    @PostMapping("/v1/accounts/{accountId}/campaigns/{campaignId}/grants")
    AccountResponse grant(@PathVariable String accountId, @PathVariable UUID campaignId, @Valid @RequestBody GrantRequest req) {
        return AccountResponse.of(grants.grant(accountId, campaignId, req.amount(), req.paymentReference()));
    }

    @GetMapping("/v1/accounts/{accountId}/campaigns/{campaignId}")
    AccountResponse account(@PathVariable String accountId, @PathVariable String campaignId) {
        return queries.account(accountId, campaignId).map(AccountResponse::of)
                .orElseThrow(() -> ApiException.notFound("account " + accountId + " in campaign " + campaignId));
    }

    @GetMapping("/v1/accounts/{accountId}/campaigns/{campaignId}/ledger")
    List<LedgerEntryResponse> ledger(@PathVariable String accountId, @PathVariable String campaignId) {
        return queries.ledger(accountId, campaignId).stream().map(LedgerEntryResponse::of).toList();
    }

    @PostMapping("/internal/v1/refunds")
    RefundResponse refund(@Valid @RequestBody RefundRequest req) {
        return RefundResponse.of(refunds.refund(req.orderId()));
    }

    @PostMapping("/internal/v1/reservations")
    ResponseEntity<ReservationResponse> reserve(@Valid @RequestBody ReserveRequest req) {
        var result = reservations.reserve(req.reservationKey(), req.accountId(), req.campaignId(), req.amount(), req.ttlSeconds());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(ReservationResponse.of(result.reservation(), result.created()));
    }

    @GetMapping("/internal/v1/reservations/{id}")
    ReservationResponse reservation(@PathVariable UUID id) {
        return queries.reservation(id).map(r -> ReservationResponse.of(r, false))
                .orElseThrow(() -> ApiException.notFound("reservation " + id));
    }
}
