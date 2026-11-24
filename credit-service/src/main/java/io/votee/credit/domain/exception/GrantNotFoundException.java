package io.votee.credit.domain.exception;

/** There is no grant for the given payment reference, so there is nothing to refund. */
public class GrantNotFoundException extends CreditException {
    public GrantNotFoundException(String message) {
        super(message);
    }
}
