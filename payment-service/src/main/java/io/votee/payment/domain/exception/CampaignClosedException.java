package io.votee.payment.domain.exception;

/** The campaign no longer sells packages. */
public class CampaignClosedException extends PaymentException {
    public CampaignClosedException(String message) {
        super(message);
    }
}
