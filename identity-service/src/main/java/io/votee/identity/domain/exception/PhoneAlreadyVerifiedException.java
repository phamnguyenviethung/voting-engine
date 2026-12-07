package io.votee.identity.domain.exception;

/** the account already has a verified phone, which cannot be removed or replaced. */
public class PhoneAlreadyVerifiedException extends IdentityException {
    public PhoneAlreadyVerifiedException(String message) {
        super(message);
    }
}
