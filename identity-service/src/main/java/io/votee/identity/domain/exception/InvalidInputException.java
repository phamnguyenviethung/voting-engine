package io.votee.identity.domain.exception;

/** the input is malformed or breaks a rule. */
public class InvalidInputException extends IdentityException {
    public InvalidInputException(String message) {
        super(message);
    }
}
