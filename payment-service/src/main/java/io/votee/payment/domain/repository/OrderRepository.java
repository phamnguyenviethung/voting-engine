package io.votee.payment.domain.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderState;

public interface OrderRepository {
    void insert(Order order, Instant now);

    Optional<Order> find(UUID id);

    /** Locks the row until the transaction ends, so concurrent provider events for one order serialize. */
    Optional<Order> findForUpdate(UUID id);

    /** A settlement order of this debt that is still waiting for payment. */
    Optional<Order> findPendingSettlement(UUID debtId);

    void setCheckout(UUID id, CheckoutInstruction checkout, Instant now);

    void updateState(UUID id, OrderState state, Instant now);

    void markRefunded(UUID id, long refundedCredits, Instant now);

    /** PENDING orders of the given providers created before {@code olderThan}, oldest first. */
    List<Order> findPendingOlderThan(Instant olderThan, Collection<String> providers, int limit);
}
