package io.votee.identity.domain.model;

import java.time.Instant;

/**
 * An RSA key pair that signs access tokens. Exactly one key is ACTIVE; a retired key stays in the
 * JWKS until {@code validUntil} so tokens signed before a rotation remain verifiable.
 * Keys are stored encoded (PKCS#8 private, X.509 public, Base64).
 */
public record SigningKey(String kid, String privateKey, String publicKey, Status status, Instant createdAt,
                         Instant validUntil) {
    public enum Status { ACTIVE, RETIRED }

    public boolean publishableAt(Instant now) {
        return status == Status.ACTIVE || (validUntil != null && now.isBefore(validUntil));
    }
}
