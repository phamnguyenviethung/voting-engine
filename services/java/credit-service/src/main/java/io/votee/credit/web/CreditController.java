package io.votee.credit.web;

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

import io.votee.credit.app.CreditService;
import io.votee.credit.app.CreditService.Account;
import io.votee.credit.app.CreditService.LedgerEntry;
import io.votee.credit.app.CreditService.Reservation;
import io.votee.platform.web.ApiException;

/**
 * Account API and the internal reservation API used by Voting Core. /internal/** must only be
 * reachable from inside the deployment network.
 */
@RestController
class CreditController {
    private final CreditService credit;

    CreditController(CreditService credit) {
        this.credit = credit;
    }

    record GrantRequest(@Positive long amount, @NotBlank String paymentReference) {}

    record ReserveRequest(@NotNull UUID reservationKey, @NotBlank String accountId, @Positive long amount, long ttlSeconds) {}

    @PostMapping("/v1/accounts/{accountId}/grants")
    Account grant(@PathVariable String accountId, @Valid @RequestBody GrantRequest req) {
        return credit.grant(accountId, req.amount(), req.paymentReference());
    }

    @GetMapping("/v1/accounts/{accountId}")
    Account account(@PathVariable String accountId) {
        return credit.account(accountId).orElseThrow(() -> ApiException.notFound("account " + accountId));
    }

    @GetMapping("/v1/accounts/{accountId}/ledger")
    List<LedgerEntry> ledger(@PathVariable String accountId) {
        return credit.ledger(accountId);
    }

    @PostMapping("/internal/v1/reservations")
    ResponseEntity<Reservation> reserve(@Valid @RequestBody ReserveRequest req) {
        Reservation r = credit.reserve(req.reservationKey(), req.accountId(), req.amount(), req.ttlSeconds());
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(r);
    }

    @GetMapping("/internal/v1/reservations/{id}")
    Reservation reservation(@PathVariable UUID id) {
        return credit.byId(id).orElseThrow(() -> ApiException.notFound("reservation " + id));
    }
}
