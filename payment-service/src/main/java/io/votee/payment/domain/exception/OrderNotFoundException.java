package io.votee.payment.domain.exception;

/** The order does not exist (or belongs to someone else). */
public class OrderNotFoundException extends PaymentException {
    public OrderNotFoundException(String message) {
        super(message);
    }
}
