package io.votee.payment.domain.model;

/**
 * PENDING → PAID | FAILED, PAID → REFUNDED | DISPUTED (ADR-0011). Provider events are delivered at
 * least once and in any order, so the lifecycle only ever moves to a state of equal or higher
 * rank, with one exception: a success event repairs a stale failure.
 */
public enum OrderState {
    PENDING, FAILED, PAID, REFUNDED, DISPUTED
}
