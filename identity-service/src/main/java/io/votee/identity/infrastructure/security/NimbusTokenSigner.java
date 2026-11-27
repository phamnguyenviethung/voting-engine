package io.votee.identity.infrastructure.security;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import io.votee.identity.application.SigningKeyService;
import io.votee.identity.application.port.TokenSigner;
import io.votee.identity.domain.model.AccessClaims;
import io.votee.identity.domain.model.Role;
import io.votee.identity.domain.model.SigningKey;
import io.votee.identity.infrastructure.config.IdentityProperties;
import io.votee.platform.auth.AuthProperties;

/**
 * Signs access tokens (RS256) with the active key. The active key is cached briefly so signing
 * does not read the database on every token; a rotation made by another instance is picked up
 * within the cache time, and the retired key stays in the JWKS for longer than that.
 */
@Component
class NimbusTokenSigner implements TokenSigner {
    private final SigningKeyService keyService;
    private final AuthProperties auth;
    private final Duration cache;

    private volatile SigningKey cached;
    private volatile RSASSASigner cachedSigner;
    private volatile Instant loadedAt = Instant.MIN;

    NimbusTokenSigner(SigningKeyService keyService, AuthProperties auth, IdentityProperties props) {
        this.keyService = keyService;
        this.auth = auth;
        this.cache = props.signingKeyCache();
    }

    @Override
    public String sign(AccessClaims c) {
        RSASSASigner signer = signer();
        try {
            var builder = new JWTClaimsSet.Builder()
                    .issuer(auth.issuer()).audience(auth.audience()).subject(c.subject())
                    .issueTime(Date.from(c.issuedAt())).expirationTime(Date.from(c.expiresAt()))
                    .jwtID(UUID.randomUUID().toString())
                    .claim("actor_type", c.actorType()).claim("identity_level", c.level().name())
                    .claim("roles", c.roles().stream().map(Role::name).sorted().toList());
            // Seconds since the epoch, like iat and exp.
            if (c.accountCreatedAt() != null) builder.claim("acct_created_at", c.accountCreatedAt().getEpochSecond());
            if (!c.authMethods().isEmpty()) builder.claim("amr", c.authMethods());
            if (c.otpVerifiedAt() != null) builder.claim("otp_verified_at", c.otpVerifiedAt().getEpochSecond());
            var claims = builder.build();
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(cached.kid()).build(), claims);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("could not sign token", e);
        }
    }

    private synchronized RSASSASigner signer() {
        if (cachedSigner == null || Instant.now().isAfter(loadedAt.plus(cache))) {
            cached = keyService.active();
            cachedSigner = new RSASSASigner(Keys.privateKey(cached));
            loadedAt = Instant.now();
        }
        return cachedSigner;
    }
}
