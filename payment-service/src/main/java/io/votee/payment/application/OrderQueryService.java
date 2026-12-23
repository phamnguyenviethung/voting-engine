package io.votee.payment.application;

import java.util.List;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.payment.domain.exception.InvalidInputException;
import io.votee.payment.domain.exception.OrderNotFoundException;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.repository.OrderRepository;

/** Read-side use cases. An order is visible only to its owner. */
public class OrderQueryService {
    static final int MAX_PAGE = 100;

    private final OrderRepository orders;

    public OrderQueryService(OrderRepository orders) {
        this.orders = orders;
    }

    /** The account's orders, newest first, optionally of one campaign: up to {@code limit + 1}, the extra one telling that more exist. */
    @Transactional(readOnly = true)
    public List<Order> list(String accountId, UUID campaignId, OrderRepository.After after, int limit) {
        if (limit < 1 || limit > MAX_PAGE) throw new InvalidInputException("limit must be between 1 and " + MAX_PAGE);
        return orders.listByAccount(accountId, campaignId, after, limit + 1);
    }

    @Transactional(readOnly = true)
    public Order get(String accountId, UUID orderId) {
        return orders.find(orderId).filter(o -> o.accountId().equals(accountId))
                .orElseThrow(() -> new OrderNotFoundException("order " + orderId + " does not exist"));
    }
}
