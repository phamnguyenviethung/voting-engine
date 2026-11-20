package io.votee.credit.domain.exception;

/** A payment reference was reused for a different grant. */
public class PaymentReferenceReusedException extends CreditException {
    public PaymentReferenceReusedException(String message) {
        super(message);
    }
}
