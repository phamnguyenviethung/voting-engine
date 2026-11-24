package io.votee.credit.domain.repository;

import java.time.Instant;
import java.util.Optional;

import io.votee.credit.domain.model.BalanceKey;
import io.votee.credit.domain.model.CreditAccount;
import io.votee.credit.domain.model.CreditAmount;

/**
 * Balances per (account, campaign). Every mutation is a single atomic statement: the database,
 * not application code, guarantees that available and reserved never go negative under
 * concurrency.
 */
public interface CreditAccountRepository {

    Optional<CreditAccount> find(BalanceKey key);

    void createIfAbsent(BalanceKey key, Instant now);

    /** available += amount. */
    void credit(BalanceKey key, CreditAmount amount, Instant now);

    /** Moves {@code amount} from available to reserved iff available ≥ amount; returns false otherwise. */
    boolean tryMoveToReserved(BalanceKey key, CreditAmount amount, Instant now);

    /** Applies the deltas of a settlement ledger entry. */
    void applyDeltas(BalanceKey key, long availableDelta, long reservedDelta, Instant now);

    /** Locks the balance row until the transaction ends; false if the balance does not exist. */
    boolean lock(BalanceKey key);

    /**
     * Removes min({@code max}, available) from available in one statement and returns the amount
     * removed (0 if the balance does not exist or is empty). Reserved credit is never touched.
     */
    long debitUpTo(BalanceKey key, long max, Instant now);
}
