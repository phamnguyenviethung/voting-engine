package io.votee.identity.domain.exception;

/** OIDC {@code redirect_uri} is missing or not in the server-side allowlist. */
public class InvalidRedirectUriException extends IdentityException {
    public InvalidRedirectUriException(String message) {
        super(message);
    }
}
