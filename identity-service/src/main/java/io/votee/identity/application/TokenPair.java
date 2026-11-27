package io.votee.identity.application;

import java.time.Instant;

/** An access token and the refresh token that renews it. */
public record TokenPair(String accessToken, Instant accessExpiresAt, String refreshToken, String actorType,
                        String identityLevel) {
}
