package io.votee.identity.domain.exception;

/** the email domain is on the list of disposable or blocked domains. */
public class EmailDomainNotAllowedException extends IdentityException {
    public EmailDomainNotAllowedException(String message) {
        super(message);
    }
}
