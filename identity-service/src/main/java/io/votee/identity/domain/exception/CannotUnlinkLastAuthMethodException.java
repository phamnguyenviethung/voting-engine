package io.votee.identity.domain.exception;

/** Refused because unlinking would leave an account without any password or external sign-in method. */
public class CannotUnlinkLastAuthMethodException extends IdentityException {
    public CannotUnlinkLastAuthMethodException(String message) {
        super(message);
    }
}
