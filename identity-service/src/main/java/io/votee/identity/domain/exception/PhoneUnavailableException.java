package io.votee.identity.domain.exception;

/** the phone is bound to another account. */
public class PhoneUnavailableException extends IdentityException {
    public PhoneUnavailableException(String message) {
        super(message);
    }
}
