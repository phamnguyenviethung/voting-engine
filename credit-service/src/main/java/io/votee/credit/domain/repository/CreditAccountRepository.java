package io.votee.credit.domain.repository;

import java.time.Instant;
import java.util.Optional;

import io.votee.credit.domain.model.AccountId;
import io.votee.credit.domain.model.CreditAccount;
import io.votee.credit.domain.model.CreditAmount;

/**
 * Balances. Every mutation is a single atomic statement: the database, not application code,
 * guarantees that available and reserved never go negative under concurrency.
 */
public interface CreditAccountRepository {

    Optional<CreditAccount> find(AccountId accountId);

    void createIfAbsent(AccountId accountId, Instant now);

    /** available += amount. */
    void credit(AccountId accountId, CreditAmount amount, Instant now);

    /** Moves {@code amount} from available to reserved iff available ≥ amount; returns false otherwise. */
    boolean tryMoveToReserved(AccountId accountId, CreditAmount amount, Instant now);

    /** Applies the deltas of a settlement ledger entry. */
    void applyDeltas(AccountId accountId, long availableDelta, long reservedDelta, Instant now);
}
