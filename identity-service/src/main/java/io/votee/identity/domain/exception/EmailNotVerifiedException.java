package io.votee.identity.domain.exception;

/** the password is right but the account has not verified its email yet. */
public class EmailNotVerifiedException extends IdentityException {
    public EmailNotVerifiedException(String message) {
        super(message);
    }
}
