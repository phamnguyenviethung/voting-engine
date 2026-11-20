package io.votee.credit.domain.exception;

/** Base of business rule violations in the credit context. */
public abstract class CreditException extends RuntimeException {
    protected CreditException(String message) {
        super(message);
    }
}
