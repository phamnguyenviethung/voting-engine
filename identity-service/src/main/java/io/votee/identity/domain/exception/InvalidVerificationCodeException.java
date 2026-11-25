package io.votee.identity.domain.exception;

/** the code is wrong, expired, used, or its challenge ran out of attempts. */
public class InvalidVerificationCodeException extends IdentityException {
    public InvalidVerificationCodeException(String message) {
        super(message);
    }
}
