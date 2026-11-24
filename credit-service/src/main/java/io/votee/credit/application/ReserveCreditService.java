package io.votee.credit.application;

import java.time.Instant;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.credit.application.port.Clock;
import io.votee.credit.domain.exception.InsufficientCreditException;
import io.votee.credit.domain.exception.InvalidInputException;
import io.votee.credit.domain.exception.ReservationKeyReusedException;
import io.votee.credit.domain.model.AccountId;
import io.votee.credit.domain.model.BalanceKey;
import io.votee.credit.domain.model.CampaignId;
import io.votee.credit.domain.model.CreditAmount;
import io.votee.credit.domain.model.Reservation;
import io.votee.credit.domain.model.ReservationRef;
import io.votee.credit.domain.model.ReservationTtl;
import io.votee.credit.domain.repository.CreditAccountRepository;
import io.votee.credit.domain.repository.LedgerRepository;
import io.votee.credit.domain.repository.ReservationRepository;
import io.votee.platform.Uuid7;

/**
 * Reserves credit from one (account, campaign) balance for a paid vote attempt (ADR-0006). Idempotent by reservation key: a retry
 * returns the existing reservation. The reservation row is inserted first, so concurrent
 * requests with the same key serialize on its unique index; the balance then moves with a
 * conditional update that can never overdraw. Insufficient credit rolls back the whole
 * transaction, including the reservation row.
 */
public class ReserveCreditService {
    private final CreditAccountRepository accounts;
    private final ReservationRepository reservations;
    private final LedgerRepository ledger;
    private final Clock clock;

    public ReserveCreditService(CreditAccountRepository accounts, ReservationRepository reservations,
                                LedgerRepository ledger, Clock clock) {
        this.accounts = accounts;
        this.reservations = reservations;
        this.ledger = ledger;
        this.clock = clock;
    }

    /** {@code created} is false when an existing reservation was returned for a retried key. */
    public record Result(Reservation reservation, boolean created) {}

    @Transactional
    public Result reserve(UUID key, String accountId, UUID campaignId, long amount, long ttlSeconds) {
        var account = new BalanceKey(new AccountId(accountId), new CampaignId(campaignId));
        if (key == null) throw new InvalidInputException("reservation_key is required");
        var credits = new CreditAmount(amount);
        Instant now = clock.now();
        Reservation r = Reservation.open(Uuid7.next(), key, account, credits, ReservationTtl.ofRequestedSeconds(ttlSeconds), now);

        if (!reservations.insertIfAbsent(r, now)) {
            Reservation existing = reservations.find(new ReservationRef.ByKey(key)).orElseThrow();
            if (!existing.sameRequestAs(account, credits)) {
                throw new ReservationKeyReusedException("reservation_key was already used with a different account, campaign or amount");
            }
            return new Result(existing, false);
        }
        if (!accounts.tryMoveToReserved(account, credits, now)) {
            throw new InsufficientCreditException("the credit balance is insufficient");
        }
        ledger.append(r.reserveEntry(), now);
        return new Result(r, true);
    }
}
