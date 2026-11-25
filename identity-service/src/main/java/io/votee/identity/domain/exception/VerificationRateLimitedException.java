package io.votee.identity.domain.exception;

import java.time.Duration;

/** too many verification codes were requested; {@link #retryAfter()} says when the next one may be sent. */
public class VerificationRateLimitedException extends IdentityException {
    private final Duration retryAfter;

    public VerificationRateLimitedException(String message, Duration retryAfter) {
        super(message);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
