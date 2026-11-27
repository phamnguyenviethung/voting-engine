package io.votee.identity.application.port;

import io.votee.identity.domain.model.OidcIdentity;

/** Outbound port for an external OpenID Connect identity provider (Authorization Code Flow + PKCE). */
public interface OidcProviderClient {
    boolean isEnabled();

    boolean isRedirectUriAllowed(String redirectUri);

    String authorizationUrl(String redirectUri, String state, String nonce, String codeChallenge);

    OidcIdentity exchangeAndVerify(String code, String redirectUri, String codeVerifier, String expectedNonce);
}
