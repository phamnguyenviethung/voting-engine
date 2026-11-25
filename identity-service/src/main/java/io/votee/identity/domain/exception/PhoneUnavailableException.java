package io.votee.identity.domain.exception;

/** the phone is bound to another account or was released too recently to be bound again. */
public class PhoneUnavailableException extends IdentityException {
    public PhoneUnavailableException(String message) {
        super(message);
    }
}
