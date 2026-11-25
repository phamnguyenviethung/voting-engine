package io.votee.identity.application.port;

/**
 * Unguessable tokens (refresh tokens, guest ids), one-time verification codes, and the one-way hash under
 * which refresh tokens and codes are stored.
 */
public interface OpaqueTokens {
    String newRefreshToken();

    String newGuestId();

    /** A six-digit code a person can type. Its strength comes from the attempt limit, not from its length. */
    String newVerificationCode();

    String hash(String token);
}
