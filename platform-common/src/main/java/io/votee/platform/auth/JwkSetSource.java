package io.votee.platform.auth;

import com.nimbusds.jose.jwk.JWKSet;

/** Where verification keys come from. {@link #refresh()} is called when a token names an unknown key id. */
public interface JwkSetSource {
    JWKSet current();

    /** Re-reads the keys; implementations throttle this so a bad token cannot trigger a request storm. */
    JWKSet refresh();
}
