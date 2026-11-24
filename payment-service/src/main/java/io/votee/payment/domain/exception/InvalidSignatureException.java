package io.votee.payment.domain.exception;

/** The webhook signature does not match. */
public class InvalidSignatureException extends PaymentException {
    public InvalidSignatureException(String message) {
        super(message);
    }
}
