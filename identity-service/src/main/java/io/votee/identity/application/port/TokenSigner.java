package io.votee.identity.application.port;

import io.votee.identity.domain.model.AccessClaims;

public interface TokenSigner {
    /** Signs the claims with the currently active key and returns the compact JWT. */
    String sign(AccessClaims claims);
}
