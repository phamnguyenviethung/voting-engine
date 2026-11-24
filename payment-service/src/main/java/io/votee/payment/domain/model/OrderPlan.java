package io.votee.payment.domain.model;

import java.util.Optional;

/**
 * What a provider event does to an order. {@code confirmsPayment} means the order has just become paid
 * (grant the credits, or settle the debt); {@code opensDebt} means a chargeback must be recorded.
 */
public record OrderPlan(OrderState next, boolean confirmsPayment, boolean opensDebt) {
    /**
     * The pure transition function. Delivery is at least once and unordered, so every event type is
     * handled in every state and the result is the same whatever the arrival order:
     * a dispute that arrives before the success first confirms the payment, then opens the debt, and
     * the late success is a no-op; a failure after a success is ignored; a success after a failure
     * repairs it. Empty when the event changes nothing.
     */
    public static Optional<OrderPlan> of(OrderState current, ProviderEventType event) {
        return Optional.ofNullable(switch (event) {
            case SUCCEEDED -> switch (current) {
                case PENDING, FAILED -> new OrderPlan(OrderState.PAID, true, false);
                default -> null;
            };
            case FAILED -> current == OrderState.PENDING ? new OrderPlan(OrderState.FAILED, false, false) : null;
            case DISPUTED -> switch (current) {
                case PENDING, FAILED -> new OrderPlan(OrderState.DISPUTED, true, true);
                case PAID, REFUNDED -> new OrderPlan(OrderState.DISPUTED, false, true);
                case DISPUTED -> null;
            };
        });
    }
}
