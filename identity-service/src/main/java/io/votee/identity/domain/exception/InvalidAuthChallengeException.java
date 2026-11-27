package io.votee.identity.domain.exception;

/** An auth challenge token or password reset token is unknown, expired, or already used. */
public class InvalidAuthChallengeException extends IdentityException {
    public InvalidAuthChallengeException(String message) {
        super(message);
    }
}
