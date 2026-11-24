package io.votee.payment.domain.exception;

/** No payment provider with that name. */
public class UnknownProviderException extends PaymentException {
    public UnknownProviderException(String message) {
        super(message);
    }
}
