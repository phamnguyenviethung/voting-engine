package io.votee.identity.domain.exception;

/** the refresh token is unknown, expired, used or revoked. */
public class InvalidRefreshTokenException extends IdentityException {
    public InvalidRefreshTokenException(String message) {
        super(message);
    }
}
