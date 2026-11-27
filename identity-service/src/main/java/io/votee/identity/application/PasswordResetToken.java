package io.votee.identity.application;

import java.time.Duration;

/** Single-use reset token returned after verifying a password-reset OTP. */
public record PasswordResetToken(String resetToken, Duration validFor) {
}
