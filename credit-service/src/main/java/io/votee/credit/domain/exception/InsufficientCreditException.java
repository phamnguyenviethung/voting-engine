package io.votee.credit.domain.exception;

/** The available balance cannot cover the request. Thrown inside the transaction, so it rolls back. */
public class InsufficientCreditException extends CreditException {
    public InsufficientCreditException(String message) {
        super(message);
    }
}
