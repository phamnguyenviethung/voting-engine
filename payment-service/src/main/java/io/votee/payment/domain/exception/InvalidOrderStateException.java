package io.votee.payment.domain.exception;

/** The order is not in a state that allows this operation. */
public class InvalidOrderStateException extends PaymentException {
    public InvalidOrderStateException(String message) {
        super(message);
    }
}
