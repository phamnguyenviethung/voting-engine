package io.votee.platform.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.nimbusds.jose.jwk.JWKSet;

import io.votee.platform.testing.TestTokens;

class JwtVerifierTest {
    final TestTokens tokens = new TestTokens("key-1");
    final JwtVerifier verifier = new JwtVerifier(new StaticJwkSetSource(new JWKSet(tokens.key().toPublicJWK())),
            "votee-identity", "votee", Clock.systemUTC(), Duration.ofSeconds(5));

    @Test
    void acceptsAValidToken() {
        Caller c = verifier.verify(tokens.admin("admin-1"));
        assertThat(c.subject()).isEqualTo("admin-1");
        assertThat(c.level()).isEqualTo(IdentityLevel.VERIFIED_ACCOUNT);
        assertThat(c.isAdmin()).isTrue();
        assertThat(c.authMethods()).isEmpty();
        assertThat(c.otpVerifiedAt()).isNull();
        assertThat(verifier.verify(tokens.account("acc-1")).level()).isEqualTo(IdentityLevel.ACCOUNT);
    }

    @Test
    void parsesAmrAndOtpVerifiedAtClaimsForStepUpChecks() {
        Instant otpAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String jwt = tokens.token("acc-1", "ACCOUNT", "ACCOUNT", List.of(), Instant.now().plusSeconds(600),
                List.of("pwd", "email_otp"), otpAt);
        Caller caller = verifier.verify(jwt);
        assertThat(caller.authMethods()).containsExactly("pwd", "email_otp");
        assertThat(caller.otpVerifiedAt()).isEqualTo(otpAt);
        assertThat(caller.hasRecentOtp(otpAt.plusSeconds(120), Duration.ofMinutes(5))).isTrue();
        assertThat(caller.hasRecentOtp(otpAt.plusSeconds(301), Duration.ofMinutes(5))).isFalse();
    }

    @Test
    void rejectsNonAccountTokens() {
        String guestToken = tokens.token("g-1", "GUEST", "GUEST", List.of(), Instant.now().plusSeconds(600));
        String spoofedType = tokens.token("g-1", "GUEST", "ACCOUNT", List.of(), Instant.now().plusSeconds(600));
        assertThatThrownBy(() -> verifier.verify(guestToken)).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> verifier.verify(spoofedType)).isInstanceOf(AuthException.class);
    }

    @Test
    void rejectsAnExpiredToken() {
        String expired = tokens.token("u", "ACCOUNT", "ACCOUNT", List.of(), Instant.now().minusSeconds(60));
        assertThatThrownBy(() -> verifier.verify(expired)).isInstanceOf(AuthException.class).hasMessageContaining("expired");
    }

    @Test
    void rejectsATamperedToken() {
        String[] parts = tokens.account("u").split("\\.");
        // swap in a payload for another subject while keeping the original signature
        String forged = parts[0] + "." + tokens.admin("someone-else").split("\\.")[1] + "." + parts[2];
        assertThatThrownBy(() -> verifier.verify(forged)).isInstanceOf(AuthException.class).hasMessageContaining("signature");
    }

    @Test
    void rejectsATokenSignedByAnotherKeyWithTheSameKeyId() {
        TestTokens attacker = new TestTokens("key-1");
        assertThatThrownBy(() -> verifier.verify(attacker.admin("evil"))).isInstanceOf(AuthException.class)
                .hasMessageContaining("signature");
    }

    @Test
    void rejectsUnsignedAndMalformedTokens() {
        String none = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"none\"}".getBytes())
                + "." + tokens.account("u").split("\\.")[1] + ".";
        assertThatThrownBy(() -> verifier.verify(none)).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> verifier.verify("not-a-token")).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> verifier.verify("")).isInstanceOf(AuthException.class);
    }

    @Test
    void rejectsAnUnknownKeyId() {
        TestTokens other = new TestTokens("key-2");
        assertThatThrownBy(() -> verifier.verify(other.account("u"))).isInstanceOf(AuthException.class)
                .hasMessageContaining("unknown signing key");
    }

    /** A rotated key becomes valid as soon as the source returns it, with no restart. */
    @Test
    void picksUpARotatedKeyOnAnUnknownKeyId() {
        TestTokens rotated = new TestTokens("key-2");
        var set = new AtomicReference<>(new JWKSet(tokens.key().toPublicJWK()));
        JwkSetSource source = new JwkSetSource() {
            @Override
            public JWKSet current() {
                return set.get();
            }

            @Override
            public JWKSet refresh() {
                set.set(new JWKSet(List.of(tokens.key().toPublicJWK(), rotated.key().toPublicJWK())));
                return set.get();
            }
        };
        JwtVerifier v = new JwtVerifier(source, "votee-identity", "votee", Clock.systemUTC(), Duration.ofSeconds(5));
        assertThat(v.verify(tokens.account("old")).subject()).isEqualTo("old");
        assertThat(v.verify(rotated.account("new")).subject()).isEqualTo("new");
        assertThat(v.verify(tokens.account("old-again")).subject()).isEqualTo("old-again"); // retired key still valid until dropped
    }

    @Test
    void rejectsAWrongIssuerOrAudience() {
        JwtVerifier otherIssuer = new JwtVerifier(new StaticJwkSetSource(new JWKSet(tokens.key().toPublicJWK())),
                "someone-else", "votee", Clock.systemUTC(), Duration.ofSeconds(5));
        assertThatThrownBy(() -> otherIssuer.verify(tokens.account("u"))).hasMessageContaining("issuer");
        JwtVerifier otherAudience = new JwtVerifier(new StaticJwkSetSource(new JWKSet(tokens.key().toPublicJWK())),
                "votee-identity", "other", Clock.systemUTC(), Duration.ofSeconds(5));
        assertThatThrownBy(() -> otherAudience.verify(tokens.account("u"))).hasMessageContaining("audience");
    }
}
