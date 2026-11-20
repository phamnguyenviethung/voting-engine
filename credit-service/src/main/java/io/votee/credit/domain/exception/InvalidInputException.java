package io.votee.credit.domain.exception;

/** Malformed command input. */
public class InvalidInputException extends CreditException {
    public InvalidInputException(String message) {
        super(message);
    }
}
