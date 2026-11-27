package io.votee.identity.domain.model;

/**
 * Why a one-time code was issued. Challenges are scoped by purpose so a code sent for one workflow
 * (e.g. password reset) can never be redeemed on another (e.g. email verification or login OTP).
 */
public enum VerificationPurpose {
    EMAIL_VERIFICATION(VerificationChannel.EMAIL),
    PHONE_VERIFICATION(VerificationChannel.PHONE),
    PASSWORD_RESET(VerificationChannel.EMAIL),
    EMAIL_OTP(VerificationChannel.EMAIL);

    private final VerificationChannel channel;

    VerificationPurpose(VerificationChannel channel) {
        this.channel = channel;
    }

    public VerificationChannel channel() {
        return channel;
    }
}
