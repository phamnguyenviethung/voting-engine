package io.votee.identity.application.port;

import java.time.Instant;

import io.votee.identity.domain.model.SigningKey;

public interface KeyPairFactory {
    /** A new, ACTIVE RSA key. */
    SigningKey generate(Instant now);
}
