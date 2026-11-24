package io.votee.platform.auth;

import java.text.ParseException;

import com.nimbusds.jose.jwk.JWKSet;

/** A fixed key set, for tests and single-key deployments. */
public final class StaticJwkSetSource implements JwkSetSource {
    private final JWKSet keys;

    public StaticJwkSetSource(JWKSet keys) {
        this.keys = keys;
    }

    public static StaticJwkSetSource parse(String json) {
        try {
            return new StaticJwkSetSource(JWKSet.parse(json));
        } catch (ParseException e) {
            throw new IllegalArgumentException("invalid JWKS JSON", e);
        }
    }

    @Override
    public JWKSet current() {
        return keys;
    }

    @Override
    public JWKSet refresh() {
        return keys;
    }
}
