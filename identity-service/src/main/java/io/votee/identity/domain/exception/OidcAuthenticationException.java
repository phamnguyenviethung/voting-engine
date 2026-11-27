package io.votee.identity.domain.exception;

/** External OIDC token exchange or ID Token verification failed. */
public class OidcAuthenticationException extends IdentityException {
    public OidcAuthenticationException(String message) {
        super(message);
    }
}
