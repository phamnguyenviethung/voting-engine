package io.votee.identity.domain.exception;

/** the account does not exist. */
public class AccountNotFoundException extends IdentityException {
    public AccountNotFoundException(String message) {
        super(message);
    }
}
