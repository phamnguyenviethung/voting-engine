package io.votee.identity.domain.exception;

/** An external OIDC identity cannot be silently auto-linked to an existing account (e.g. privileged role or conflicting link). */
public class AccountLinkRequiredException extends IdentityException {
    public AccountLinkRequiredException(String message) {
        super(message);
    }
}
