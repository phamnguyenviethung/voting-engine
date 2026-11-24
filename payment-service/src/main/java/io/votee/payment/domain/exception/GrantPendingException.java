package io.votee.payment.domain.exception;

/** The credits of this order have not reached credit-service yet; try again shortly. */
public class GrantPendingException extends PaymentException {
    public GrantPendingException(String message) {
        super(message);
    }
}
