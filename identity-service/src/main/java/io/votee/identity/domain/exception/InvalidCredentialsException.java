package io.votee.identity.domain.exception;

/** the email or password is wrong. */
public class InvalidCredentialsException extends IdentityException {
    public InvalidCredentialsException(String message) {
        super(message);
    }
}
