package io.votee.identity.application;

import java.time.Duration;

/** Returned when starting an OIDC Authorization Code + PKCE login flow. */
public record OidcAuthorizationStart(String authorizationUrl, String state, Duration validFor) {
}
