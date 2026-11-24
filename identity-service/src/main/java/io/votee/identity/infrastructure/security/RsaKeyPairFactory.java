package io.votee.identity.infrastructure.security;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import org.springframework.stereotype.Component;

import io.votee.identity.application.port.KeyPairFactory;
import io.votee.identity.domain.model.SigningKey;

/** 2048-bit RSA keys, identified by a random key id. */
@Component
class RsaKeyPairFactory implements KeyPairFactory {
    @Override
    public SigningKey generate(Instant now) {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            KeyPair pair = gen.generateKeyPair();
            return new SigningKey("k-" + UUID.randomUUID().toString().substring(0, 8),
                    Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                    Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                    SigningKey.Status.ACTIVE, now, null);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
