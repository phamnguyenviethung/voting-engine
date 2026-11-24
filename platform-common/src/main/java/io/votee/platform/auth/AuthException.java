package io.votee.platform.auth;

/** A token that must not be trusted: missing, malformed, expired, tampered or signed by an unknown key. */
public class AuthException extends RuntimeException {
    public AuthException(String message) {
        super(message);
    }
}
