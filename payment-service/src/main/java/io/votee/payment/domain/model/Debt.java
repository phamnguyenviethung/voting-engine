package io.votee.payment.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * What a chargeback costs: the disputed order's amount. It is a debt of the (account, campaign), never a
 * negative credit balance, and it blocks purchases there until a settlement order is paid.
 */
public record Debt(UUID id, String accountId, UUID campaignId, UUID orderId, long amount, String currency,
                   DebtState state, Instant createdAt) {

    public static Debt open(UUID id, Order disputed, Instant now) {
        return new Debt(id, disputed.accountId(), disputed.campaignId(), disputed.id(), disputed.amount(),
                disputed.currency(), DebtState.OPEN, now);
    }
}
