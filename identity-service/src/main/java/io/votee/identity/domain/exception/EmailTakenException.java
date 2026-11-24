package io.votee.identity.domain.exception;

/** an account with this email already exists. */
public class EmailTakenException extends IdentityException {
    public EmailTakenException(String message) {
        super(message);
    }
}
