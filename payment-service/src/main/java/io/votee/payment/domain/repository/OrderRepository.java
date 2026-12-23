package io.votee.payment.domain.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderState;

public interface OrderRepository {
    /** Inserts a PENDING order unless one with the same {@link Order#pendingKey()} is still PENDING. */
    boolean insertIfNonePending(Order order, Instant now);

    /** The order that is still PENDING under this {@link Order#pendingKey()}. */
    Optional<Order> findPending(String pendingKey);

    Optional<Order> find(UUID id);

    /** The last order of the previous page. */
    record After(Instant createdAt, UUID orderId) {}

    /** Orders of the account, newest first, after {@code after}; {@code campaignId} and {@code after} may be null. */
    List<Order> listByAccount(String accountId, UUID campaignId, After after, int limit);

    /** Locks the row until the transaction ends, so concurrent provider events for one order serialize. */
    Optional<Order> findForUpdate(UUID id);

    /** A settlement order of this debt that is still waiting for payment. */
    Optional<Order> findPendingSettlement(UUID debtId);

    void updateState(UUID id, OrderState state, Instant now);

    void markRefunded(UUID id, long refundedCredits, Instant now);

    /**
     * Takes PENDING orders of the given providers created before {@code olderThan}, the ones not reconciled for longest
     * first, and marks them reconciled at {@code now}, so that every order gets its turn. Concurrent callers get different orders.
     */
    List<Order> claimPendingForReconciliation(Instant olderThan, Collection<String> providers, int limit, Instant now);
}
