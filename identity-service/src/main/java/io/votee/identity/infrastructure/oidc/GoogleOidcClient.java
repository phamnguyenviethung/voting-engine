package io.votee.identity.infrastructure.oidc;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.OidcProviderClient;
import io.votee.identity.domain.exception.InvalidInputException;
import io.votee.identity.domain.exception.OidcAuthenticationException;
import io.votee.identity.domain.model.AuthProvider;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.OidcIdentity;
import io.votee.identity.infrastructure.config.IdentityProperties;
import io.votee.platform.auth.AuthException;
import io.votee.platform.auth.RemoteJwkSetSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Stateless OpenID Connect client for Google (Authorization Code Flow + PKCE S256).
 * Exchanges the authorization code server-to-server over HTTPS and verifies the RS256 ID Token locally against
 * Google's cached JWKS per OIDC Core 1.0 §3.1.3.7 (signature, {@code iss}, {@code aud}/{@code azp}, {@code exp},
 * {@code nbf}, {@code nonce}, {@code sub}, and {@code email_verified = true}).
 */
@Component
class GoogleOidcClient implements OidcProviderClient {
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(5);

    private final IdentityProperties.GoogleOidc config;
    private final Set<String> allowedRedirectUris;
    private final Set<String> validIssuers;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private volatile RemoteJwkSetSource jwks;

    GoogleOidcClient(IdentityProperties props, ObjectMapper mapper, Clock clock) {
        this.config = props.oidc().google();
        this.allowedRedirectUris = Set.copyOf(config.allowedRedirectUris());
        this.validIssuers = Set.copyOf(config.issuers());
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public boolean isEnabled() {
        return config.enabled()
                && config.clientId() != null && !config.clientId().isBlank()
                && config.clientSecret() != null && !config.clientSecret().isBlank();
    }

    @Override
    public boolean isRedirectUriAllowed(String redirectUri) {
        return allowedRedirectUris.contains(redirectUri);
    }

    @Override
    public String authorizationUrl(String redirectUri, String state, String nonce, String codeChallenge) {
        String sep = config.authorizationUri().contains("?") ? "&" : "?";
        return config.authorizationUri() + sep
                + "response_type=code"
                + "&scope=" + enc("openid email profile")
                + "&client_id=" + enc(config.clientId())
                + "&redirect_uri=" + enc(redirectUri)
                + "&state=" + enc(state)
                + "&nonce=" + enc(nonce)
                + "&code_challenge=" + enc(codeChallenge)
                + "&code_challenge_method=S256";
    }

    @Override
    public OidcIdentity exchangeAndVerify(String code, String redirectUri, String codeVerifier, String expectedNonce) {
        String idToken = exchangeCode(code, redirectUri, codeVerifier);
        return verifyIdToken(idToken, expectedNonce);
    }

    private String exchangeCode(String code, String redirectUri, String codeVerifier) {
        String form = "grant_type=authorization_code"
                + "&code=" + enc(code)
                + "&redirect_uri=" + enc(redirectUri)
                + "&client_id=" + enc(config.clientId())
                + "&client_secret=" + enc(config.clientSecret())
                + "&code_verifier=" + enc(codeVerifier);
        HttpRequest req = HttpRequest.newBuilder(URI.create(config.tokenUri()))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        try {
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                throw new OidcAuthenticationException("Google rejected the authorization code");
            }
            JsonNode body = mapper.readTree(res.body());
            String idToken = body.path("id_token").asString("");
            if (idToken.isBlank()) {
                throw new OidcAuthenticationException("Google token response did not include an id_token");
            }
            return idToken;
        } catch (OidcAuthenticationException e) {
            throw e;
        } catch (IOException e) {
            throw new OidcAuthenticationException("could not reach Google token endpoint");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OidcAuthenticationException("Google token exchange was interrupted");
        }
    }

    private OidcIdentity verifyIdToken(String rawIdToken, String expectedNonce) {
        SignedJWT jwt;
        try {
            jwt = SignedJWT.parse(rawIdToken);
        } catch (ParseException e) {
            throw new OidcAuthenticationException("malformed Google id_token");
        }
        if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())) {
            throw new OidcAuthenticationException("unsupported Google id_token signing algorithm");
        }
        String kid = jwt.getHeader().getKeyID();
        if (kid == null || kid.isBlank()) {
            throw new OidcAuthenticationException("Google id_token has no key id");
        }

        RSAKey key = resolveKey(kid);
        try {
            if (!jwt.verify(new RSASSAVerifier(key.toRSAPublicKey()))) {
                throw new OidcAuthenticationException("invalid Google id_token signature");
            }
            return extractIdentity(jwt.getJWTClaimsSet(), expectedNonce);
        } catch (JOSEException | ParseException e) {
            throw new OidcAuthenticationException("invalid Google id_token");
        }
    }

    private RSAKey resolveKey(String kid) {
        RemoteJwkSetSource source = jwkSource();
        try {
            RSAKey key = findRsaKey(source.current(), kid);
            if (key == null) key = findRsaKey(source.refresh(), kid);
            if (key == null) throw new OidcAuthenticationException("unknown Google signing key");
            return key;
        } catch (AuthException e) {
            throw new OidcAuthenticationException("Google signing keys are unavailable");
        }
    }

    private RemoteJwkSetSource jwkSource() {
        RemoteJwkSetSource existing = jwks;
        if (existing != null) return existing;
        synchronized (this) {
            if (jwks == null) {
                jwks = new RemoteJwkSetSource(config.jwksUri(), config.jwksTtl(), Duration.ofSeconds(10));
            }
            return jwks;
        }
    }

    private static RSAKey findRsaKey(JWKSet set, String kid) {
        JWK key = set.getKeyByKeyId(kid);
        return key instanceof RSAKey rsa ? rsa : null;
    }

    private OidcIdentity extractIdentity(JWTClaimsSet claims, String expectedNonce) throws ParseException {
        String issuer = claims.getIssuer();
        if (issuer == null || !validIssuers.contains(issuer)) {
            throw new OidcAuthenticationException("unexpected Google id_token issuer");
        }
        List<String> aud = claims.getAudience();
        if (aud == null || !aud.contains(config.clientId())) {
            throw new OidcAuthenticationException("Google id_token audience does not match client_id");
        }
        if (aud.size() > 1) {
            String azp = claims.getStringClaim("azp");
            if (!config.clientId().equals(azp)) {
                throw new OidcAuthenticationException("Google id_token authorized party does not match client_id");
            }
        }
        Date exp = claims.getExpirationTime();
        if (exp == null) {
            throw new OidcAuthenticationException("Google id_token has no expiry");
        }
        Instant now = clock.now();
        if (now.isAfter(exp.toInstant().plus(CLOCK_SKEW))) {
            throw new OidcAuthenticationException("Google id_token has expired");
        }
        Date nbf = claims.getNotBeforeTime();
        if (nbf != null && now.isBefore(nbf.toInstant().minus(CLOCK_SKEW))) {
            throw new OidcAuthenticationException("Google id_token is not yet valid");
        }
        String nonce = claims.getStringClaim("nonce");
        if (nonce == null || !MessageDigest.isEqual(
                nonce.getBytes(StandardCharsets.UTF_8), expectedNonce.getBytes(StandardCharsets.UTF_8))) {
            throw new OidcAuthenticationException("Google id_token nonce mismatch");
        }
        String subject = claims.getSubject();
        if (subject == null || subject.isBlank()) {
            throw new OidcAuthenticationException("Google id_token has no subject");
        }
        String rawEmail = claims.getStringClaim("email");
        Boolean verified = claims.getBooleanClaim("email_verified");
        if (rawEmail == null || rawEmail.isBlank() || !Boolean.TRUE.equals(verified)) {
            throw new OidcAuthenticationException("Google account does not have a verified email");
        }
        Email email;
        try {
            email = new Email(rawEmail);
        } catch (InvalidInputException e) {
            throw new OidcAuthenticationException("Google account email is not valid");
        }
        return new OidcIdentity(AuthProvider.GOOGLE, subject, email, true);
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
