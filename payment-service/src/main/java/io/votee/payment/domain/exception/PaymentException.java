package io.votee.payment.domain.exception;

/** Base of business rule violations in the payment context. */
public abstract class PaymentException extends RuntimeException {
    protected PaymentException(String message) {
        super(message);
    }
}
