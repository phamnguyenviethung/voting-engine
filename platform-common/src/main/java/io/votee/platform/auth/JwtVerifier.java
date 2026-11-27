package io.votee.platform.auth;

import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * Verifies access tokens locally: RS256 only, a known key id, a valid signature,
 * issuer, audience and time window. Any failure is an {@link AuthException}; nothing is trusted
 * before the signature has been checked.
 */
public final class JwtVerifier {
    private final JwkSetSource keys;
    private final String issuer;
    private final String audience;
    private final Clock clock;
    private final Duration skew;

    public JwtVerifier(JwkSetSource keys, String issuer, String audience, Clock clock, Duration skew) {
        this.keys = keys;
        this.issuer = issuer;
        this.audience = audience;
        this.clock = clock;
        this.skew = skew;
    }

    public Caller verify(String token) {
        SignedJWT jwt;
        try {
            jwt = SignedJWT.parse(token);
        } catch (ParseException e) {
            throw new AuthException("malformed token");
        }
        if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())) {
            throw new AuthException("unsupported signing algorithm");
        }
        String kid = jwt.getHeader().getKeyID();
        if (kid == null) throw new AuthException("token has no key id");

        RSAKey key = find(kid);
        if (key == null) {
            key = findAfter(keys.refresh(), kid);
            if (key == null) throw new AuthException("unknown signing key");
        }
        try {
            if (!jwt.verify(new RSASSAVerifier(key.toRSAPublicKey()))) throw new AuthException("invalid signature");
            return toCaller(jwt.getJWTClaimsSet());
        } catch (JOSEException | ParseException e) {
            throw new AuthException("invalid token");
        }
    }

    private RSAKey find(String kid) {
        return findAfter(keys.current(), kid);
    }

    private static RSAKey findAfter(com.nimbusds.jose.jwk.JWKSet set, String kid) {
        JWK k = set.getKeyByKeyId(kid);
        return k instanceof RSAKey r ? r : null;
    }

    private Caller toCaller(JWTClaimsSet c) throws ParseException {
        if (!issuer.equals(c.getIssuer())) throw new AuthException("wrong issuer");
        List<String> aud = c.getAudience();
        if (aud == null || !aud.contains(audience)) throw new AuthException("wrong audience");
        Date exp = c.getExpirationTime();
        if (exp == null) throw new AuthException("token has no expiry");
        Date now = Date.from(clock.instant());
        if (now.after(Date.from(exp.toInstant().plus(skew)))) throw new AuthException("token expired");
        Date nbf = c.getNotBeforeTime();
        if (nbf != null && now.before(Date.from(nbf.toInstant().minus(skew)))) throw new AuthException("token not yet valid");
        String sub = c.getSubject();
        if (sub == null || sub.isBlank()) throw new AuthException("token has no subject");

        String type = c.getStringClaim("actor_type");
        String level = c.getStringClaim("identity_level");
        if (type == null || level == null) throw new AuthException("token has no identity claims");
        if (!"ACCOUNT".equals(type)) throw new AuthException("unsupported actor type");
        IdentityLevel parsed;
        try {
            parsed = IdentityLevel.valueOf(level);
        } catch (IllegalArgumentException e) {
            throw new AuthException("unknown identity level");
        }
        List<String> roles = c.getStringListClaim("roles");
        Set<String> roleSet = roles == null ? Set.of() : new HashSet<>(roles);
        List<String> amr = c.getStringListClaim("amr");
        Long otpEpoch = c.getLongClaim("otp_verified_at");
        Instant otpVerifiedAt = otpEpoch == null ? null : Instant.ofEpochSecond(otpEpoch);
        return new Caller(sub, type, parsed, Set.copyOf(roleSet), amr == null ? List.of() : List.copyOf(amr), otpVerifiedAt);
    }
}
