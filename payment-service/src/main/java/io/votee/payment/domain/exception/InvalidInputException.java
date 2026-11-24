package io.votee.payment.domain.exception;

/** The request is malformed or breaks a rule. */
public class InvalidInputException extends PaymentException {
    public InvalidInputException(String message) {
        super(message);
    }
}
