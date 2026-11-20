package io.votee.credit.domain.exception;

/** A reservation key was reused with a different account or amount. */
public class ReservationKeyReusedException extends CreditException {
    public ReservationKeyReusedException(String message) {
        super(message);
    }
}
