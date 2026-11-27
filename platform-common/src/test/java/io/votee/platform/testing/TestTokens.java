package io.votee.platform.testing;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/** Mints access tokens signed by a throwaway key, and publishes the matching JWKS, for tests. */
public final class TestTokens {
    /** The value of {@code votee.internal.token} in service tests. */
    public static final String INTERNAL_TOKEN = "test-internal-token";

    private final RSAKey key;

    public TestTokens() {
        this(UUID.randomUUID().toString());
    }

    public TestTokens(String kid) {
        try {
            this.key = new RSAKeyGenerator(2048).keyID(kid).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public RSAKey key() {
        return key;
    }

    /** The public JWKS document services are configured with ({@code votee.auth.jwks}). */
    public String jwks() {
        return new JWKSet(key.toPublicJWK()).toString();
    }

    public String admin(String subject) {
        return token(subject, "ACCOUNT", "VERIFIED_ACCOUNT", List.of("ADMIN"), Instant.now().plusSeconds(600));
    }

    public String account(String subject) {
        return token(subject, "ACCOUNT", "ACCOUNT", List.of(), Instant.now().plusSeconds(600));
    }

    public String auditor(String subject) {
        return token(subject, "ACCOUNT", "VERIFIED_ACCOUNT", List.of("AUDITOR"), Instant.now().plusSeconds(600));
    }

    public String token(String subject, String actorType, String level, List<String> roles, Instant expiresAt) {
        return token(subject, actorType, level, roles, expiresAt, List.of(), null);
    }

    public String token(String subject, String actorType, String level, List<String> roles, Instant expiresAt,
                        List<String> amr, Instant otpVerifiedAt) {
        try {
            var builder = new JWTClaimsSet.Builder()
                    .issuer("votee-identity").audience("votee").subject(subject)
                    .issueTime(new Date()).expirationTime(Date.from(expiresAt)).jwtID(UUID.randomUUID().toString())
                    .claim("actor_type", actorType).claim("identity_level", level).claim("roles", roles);
            if (amr != null && !amr.isEmpty()) builder.claim("amr", amr);
            if (otpVerifiedAt != null) builder.claim("otp_verified_at", otpVerifiedAt.getEpochSecond());
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), builder.build());
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
