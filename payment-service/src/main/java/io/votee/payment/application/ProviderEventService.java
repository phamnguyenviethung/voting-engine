package io.votee.payment.application;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.PaymentEventPublisher;
import io.votee.payment.domain.exception.OrderNotFoundException;
import io.votee.payment.domain.model.Debt;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderPlan;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.domain.repository.DebtRepository;
import io.votee.payment.domain.repository.OrderRepository;
import io.votee.payment.domain.repository.WebhookEventRepository;
import io.votee.platform.Uuid7;

/**
 * Applies provider notifications. Everything happens in one transaction:
 * <ol>
 *   <li>the event id is recorded first, so a redelivery (also a concurrent one) is a no-op;</li>
 *   <li>the order row is locked, so events for one order serialize;</li>
 *   <li>the transition comes from {@link OrderPlan}, which converges whatever the arrival order;</li>
 *   <li>PaymentConfirmed is written to the outbox in the same transaction as the state change.</li>
 * </ol>
 * An event for an unknown order, or for an order of another provider, rolls the whole transaction back (the event id is not kept), so the
 * provider's retry can succeed once the order exists.
 */
public class ProviderEventService {
    private static final Logger log = LoggerFactory.getLogger(ProviderEventService.class);

    public enum Outcome { APPLIED, DUPLICATE, IGNORED, AMOUNT_MISMATCH }

    private final OrderRepository orders;
    private final DebtRepository debts;
    private final WebhookEventRepository webhooks;
    private final PaymentEventPublisher publisher;
    private final Clock clock;

    public ProviderEventService(OrderRepository orders, DebtRepository debts, WebhookEventRepository webhooks,
                                PaymentEventPublisher publisher, Clock clock) {
        this.orders = orders;
        this.debts = debts;
        this.webhooks = webhooks;
        this.publisher = publisher;
        this.clock = clock;
    }

    @Transactional
    public Outcome handle(String providerName, ProviderEvent event) {
        Instant now = clock.now();
        if (!webhooks.insertIfAbsent(providerName, event, now)) return Outcome.DUPLICATE;

        Order order = orders.findForUpdate(event.orderId())
                .orElseThrow(() -> new OrderNotFoundException("order " + event.orderId() + " does not exist"));
        // Each provider vouches only for its own orders: another provider's (possibly weaker) credential must not confirm this one.
        if (!order.provider().equals(providerName)) {
            log.warn("provider {} sent event {} for order {}, which belongs to provider {}", providerName, event.eventId(), order.id(), order.provider());
            throw new OrderNotFoundException("order " + event.orderId() + " does not exist for provider " + providerName);
        }
        // A payment for another amount is recorded (so the delivery is not retried) but never confirms the order.
        if (event.type() == ProviderEventType.SUCCEEDED && event.amount() != null && event.amount() != order.amount()) {
            log.warn("event {} pays {} for order {} priced at {}; not applied", event.eventId(), event.amount(), order.id(), order.amount());
            return Outcome.AMOUNT_MISMATCH;
        }
        var plan = OrderPlan.of(order.state(), event.type());
        if (plan.isEmpty()) {
            log.debug("event {} ({}) changes nothing for order {} in state {}", event.eventId(), event.type(), order.id(), order.state());
            return Outcome.IGNORED;
        }
        orders.updateState(order.id(), plan.get().next(), now);
        if (plan.get().confirmsPayment()) confirm(order, now);
        if (plan.get().opensDebt()) debts.insertIfAbsent(Debt.open(Uuid7.next(), order, now), now);
        return Outcome.APPLIED;
    }

    /** A purchase grants credit through the outbox; a settlement order pays its debt off and grants nothing. */
    private void confirm(Order order, Instant now) {
        if (order.isSettlement()) {
            debts.settle(order.debtId(), order.id(), now);
        } else {
            publisher.paymentConfirmed(order, now);
        }
    }
}
