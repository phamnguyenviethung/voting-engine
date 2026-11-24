package io.votee.identity.application;

import java.time.Instant;

/** An access token and, for accounts, the refresh token that renews it. Guests have no refresh token. */
public record TokenPair(String accessToken, Instant accessExpiresAt, String refreshToken, String actorType,
                        String identityLevel) {
}
