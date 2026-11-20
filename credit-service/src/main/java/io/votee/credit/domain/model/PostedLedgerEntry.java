package io.votee.credit.domain.model;

import java.time.Instant;

/** A ledger entry as stored, with its sequence number and time. */
public record PostedLedgerEntry(long entryId, LedgerEntryType type, long availableDelta, long reservedDelta,
                                String reference, Instant createdAt) {
}
