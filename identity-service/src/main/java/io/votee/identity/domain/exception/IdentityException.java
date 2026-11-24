package io.votee.identity.domain.exception;

/** Base of business rule violations in the identity context. */
public abstract class IdentityException extends RuntimeException {
    protected IdentityException(String message) {
        super(message);
    }
}
