package io.votee.credit.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import io.votee.credit.domain.model.BalanceKey;
import io.votee.credit.domain.model.LedgerEntry;
import io.votee.credit.domain.model.LedgerEntryType;
import io.votee.credit.domain.model.PostedLedgerEntry;

/** Append-only ledger; (type, reference) is unique. */
public interface LedgerRepository {

    /** Appends unless an entry with the same (type, reference) exists; returns false in that case. */
    boolean appendIfAbsent(LedgerEntry entry, Instant now);

    void append(LedgerEntry entry, Instant now);

    Optional<LedgerEntry> find(LedgerEntryType type, String reference);

    List<PostedLedgerEntry> listByBalance(BalanceKey key);
}
