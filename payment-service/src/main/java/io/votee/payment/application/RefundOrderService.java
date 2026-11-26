package io.votee.payment.application;

import java.util.UUID;

import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.CreditRefunds;
import io.votee.payment.domain.exception.InvalidOrderStateException;
import io.votee.payment.domain.exception.OrderNotFoundException;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderState;
import io.votee.payment.domain.repository.OrderRepository;

/**
 * Refunds the unspent credit of a paid purchase (operator action). credit-service decides the amount,
 * min(granted, available), and is idempotent by order id, so repeating this call is safe. Spent credit
 * is not refundable; moving money back to the buyer is the provider's business and out of scope.
 *
 * <p>Not transactional: the call to credit-service can take seconds, and a transaction around it would hold a database
 * connection and the order's row lock, blocking the provider's webhooks for that order. Each step is safe on its own: the
 * refund is one decision per order in credit-service, and recording it is one conditional statement. A webhook that
 * disputes the order while credit-service answers wins the state; the refunded amount is still recorded.
 */
public class RefundOrderService {
    private final OrderRepository orders;
    private final CreditRefunds credit;
    private final Clock clock;

    public RefundOrderService(OrderRepository orders, CreditRefunds credit, Clock clock) {
        this.orders = orders;
        this.credit = credit;
        this.clock = clock;
    }

    public Order refund(UUID orderId) {
        Order order = orders.find(orderId).orElseThrow(() -> new OrderNotFoundException("order " + orderId + " does not exist"));
        if (order.isSettlement() || order.state() != OrderState.PAID) {
            throw new InvalidOrderStateException("only a paid purchase can be refunded; this order is " + order.state());
        }
        CreditRefunds.Result result = credit.refund(orderId);
        orders.markRefunded(orderId, result.refunded(), clock.now());
        return orders.find(orderId).orElseThrow();
    }
}
