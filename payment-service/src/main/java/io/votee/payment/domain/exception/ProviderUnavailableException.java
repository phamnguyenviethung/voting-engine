package io.votee.payment.domain.exception;

/** The provider exists, but this campaign (or this currency) cannot use it right now. */
public class ProviderUnavailableException extends PaymentException {
    public ProviderUnavailableException(String message) {
        super(message);
    }
}
