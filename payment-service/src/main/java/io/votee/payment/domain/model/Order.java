package io.votee.payment.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An attempt to pay. The amount, currency and credits are a snapshot of the package taken when the
 * order was created: a later price change never changes this order (ADR-0011).
 */
public record Order(UUID id, String accountId, UUID campaignId, UUID packageId, OrderKind kind, long amount,
                    String currency, long credits, OrderState state, UUID debtId, CheckoutInstruction checkout,
                    long refundedCredits, Instant createdAt) {

    public Order {
        Objects.requireNonNull(id);
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(campaignId);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(state);
        if (amount <= 0) throw new IllegalArgumentException("amount must be positive");
        if (kind == OrderKind.PURCHASE && (packageId == null || credits <= 0)) throw new IllegalArgumentException("a purchase has a package and credits");
        if (kind == OrderKind.DEBT_SETTLEMENT && (debtId == null || credits != 0)) throw new IllegalArgumentException("a settlement has a debt and no credits");
    }

    public static Order purchase(UUID id, String accountId, PackageOffer offer, Instant now) {
        return new Order(id, accountId, offer.campaignId(), offer.packageId(), OrderKind.PURCHASE, offer.price(),
                offer.currency(), offer.credits(), OrderState.PENDING, null, null, 0, now);
    }

    public static Order settlement(UUID id, Debt debt, Instant now) {
        return new Order(id, debt.accountId(), debt.campaignId(), null, OrderKind.DEBT_SETTLEMENT, debt.amount(),
                debt.currency(), 0, OrderState.PENDING, debt.id(), null, 0, now);
    }

    public boolean isSettlement() {
        return kind == OrderKind.DEBT_SETTLEMENT;
    }
}
