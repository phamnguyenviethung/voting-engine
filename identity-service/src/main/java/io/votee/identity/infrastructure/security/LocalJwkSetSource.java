package io.votee.identity.infrastructure.security;

import java.util.List;

import org.springframework.stereotype.Component;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;

import io.votee.identity.application.SigningKeyService;
import io.votee.platform.auth.JwkSetSource;

/** identity-service verifies its own tokens (e.g. {@code /v1/accounts/me}) against its own keys. */
@Component
public class LocalJwkSetSource implements JwkSetSource {
    private final SigningKeyService keys;

    public LocalJwkSetSource(SigningKeyService keys) {
        this.keys = keys;
    }

    @Override
    public JWKSet current() {
        return new JWKSet(keys.publishable().stream().map(k -> (JWK) Keys.publicJwk(k)).toList());
    }

    @Override
    public JWKSet refresh() {
        return current();
    }

    /** The JWKS document served at {@code /.well-known/jwks.json}. */
    public String json() {
        return current().toString();
    }
}
