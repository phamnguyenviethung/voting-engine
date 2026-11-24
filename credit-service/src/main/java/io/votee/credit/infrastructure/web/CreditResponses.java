package io.votee.credit.infrastructure.web;

import java.time.Instant;
import java.util.UUID;

import io.votee.credit.application.RefundCreditService;
import io.votee.credit.domain.model.CreditAccount;
import io.votee.credit.domain.model.PostedLedgerEntry;
import io.votee.credit.domain.model.Reservation;

/** JSON shapes of the credit API (snake_case via the global naming strategy). */
final class CreditResponses {
    private CreditResponses() {}

    record AccountResponse(String accountId, UUID campaignId, long available, long reserved) {
        static AccountResponse of(CreditAccount a) {
            return new AccountResponse(a.key().accountId().value(), a.key().campaignId().value(), a.available(), a.reserved());
        }
    }

    record ReservationResponse(UUID reservationId, UUID reservationKey, String accountId, UUID campaignId, long amount,
                               String state, Instant expiresAt, boolean created) {
        static ReservationResponse of(Reservation r, boolean created) {
            return new ReservationResponse(r.reservationId(), r.reservationKey(), r.accountId().value(),
                    r.campaignId().value(), r.amount().value(), r.state().name(), r.expiresAt(), created);
        }
    }

    record RefundResponse(String orderId, String accountId, UUID campaignId, long granted, long refunded, boolean created) {
        static RefundResponse of(RefundCreditService.Result r) {
            return new RefundResponse(r.orderId(), r.key().accountId().value(), r.key().campaignId().value(),
                    r.granted(), r.refunded(), r.created());
        }
    }

    record LedgerEntryResponse(long entryId, String entryType, long availableDelta, long reservedDelta, String reference,
                               Instant createdAt) {
        static LedgerEntryResponse of(PostedLedgerEntry e) {
            return new LedgerEntryResponse(e.entryId(), e.type().name(), e.availableDelta(), e.reservedDelta(),
                    e.reference(), e.createdAt());
        }
    }
}
