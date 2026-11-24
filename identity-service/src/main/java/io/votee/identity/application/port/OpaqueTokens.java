package io.votee.identity.application.port;

/** Unguessable tokens (refresh tokens, guest ids) and the one-way hash under which refresh tokens are stored. */
public interface OpaqueTokens {
    String newRefreshToken();

    String newGuestId();

    String hash(String token);
}
