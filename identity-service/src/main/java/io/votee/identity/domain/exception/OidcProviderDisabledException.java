package io.votee.identity.domain.exception;

/** Requested OIDC provider is not enabled/configured in this deployment. */
public class OidcProviderDisabledException extends IdentityException {
    public OidcProviderDisabledException(String message) {
        super(message);
    }
}
