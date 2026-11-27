package io.votee.identity.domain.exception;

import java.time.Duration;

/**
 * Thrown when an authentication or sensitive account action requires Email OTP verification before completing.
 * For login-time challenges {@code challengeToken} is present so the unauthenticated caller can request and verify
 * an OTP; for authenticated step-up {@code challengeToken} is null and the caller uses {@code /v1/accounts/me/email-otp/*}.
 */
public class EmailOtpRequiredException extends IdentityException {
    private final String challengeToken;
    private final String maskedTarget;
    private final Duration expiresIn;

    public EmailOtpRequiredException(String message, String challengeToken, String maskedTarget, Duration expiresIn) {
        super(message);
        this.challengeToken = challengeToken;
        this.maskedTarget = maskedTarget;
        this.expiresIn = expiresIn;
    }

    public static EmailOtpRequiredException forLogin(String challengeToken, String maskedTarget, Duration expiresIn) {
        return new EmailOtpRequiredException("email OTP verification is required to complete sign-in",
                challengeToken, maskedTarget, expiresIn);
    }

    public static EmailOtpRequiredException forStepUp(String maskedTarget) {
        return new EmailOtpRequiredException("recent email OTP verification is required for this action",
                null, maskedTarget, null);
    }

    public String challengeToken() {
        return challengeToken;
    }

    public String maskedTarget() {
        return maskedTarget;
    }

    public Duration expiresIn() {
        return expiresIn;
    }
}
