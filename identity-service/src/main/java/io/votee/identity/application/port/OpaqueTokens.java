package io.votee.identity.application.port;

/**
 * Unguessable refresh tokens, one-time verification codes, and the one-way hash under
 * which refresh tokens and codes are stored.
 */
public interface OpaqueTokens {
    String newRefreshToken();

    /** Single-use opaque token issued after verifying a password-reset OTP. */
    String newResetToken();

    /** Single-use opaque token representing a pending login Email OTP challenge. */
    String newChallengeToken();

    /** 256-bit URL-safe random token suitable for OIDC state, nonce, and PKCE code_verifier. */
    String newOidcToken();

    /** A six-digit code a person can type. Its strength comes from the attempt limit, not from its length. */
    String newVerificationCode();

    String hash(String token);

    /** Base64url-encoded (unpadded) SHA-256 digest used for PKCE S256 code_challenge. */
    String sha256Base64Url(String value);
}
