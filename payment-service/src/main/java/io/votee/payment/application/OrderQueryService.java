package io.votee.payment.application;

import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.payment.domain.exception.OrderNotFoundException;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.repository.OrderRepository;

/** Read-side use cases. An order is visible only to its owner. */
public class OrderQueryService {
    private final OrderRepository orders;

    public OrderQueryService(OrderRepository orders) {
        this.orders = orders;
    }

    @Transactional(readOnly = true)
    public Order get(String accountId, UUID orderId) {
        return orders.find(orderId).filter(o -> o.accountId().equals(accountId))
                .orElseThrow(() -> new OrderNotFoundException("order " + orderId + " does not exist"));
    }
}
