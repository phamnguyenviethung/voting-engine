package io.votee.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import io.votee.identity.application.port.MailSender;
import io.votee.platform.auth.Caller;
import io.votee.platform.auth.IdentityLevel;
import io.votee.platform.auth.JwtVerifier;
import io.votee.platform.auth.RemoteJwkSetSource;
import io.votee.platform.testing.DatabaseFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end tests of Google OpenID Connect Authorization Code Flow + PKCE (S256) against a local mock OIDC
 * provider serving a real RSA JWKS and validating PKCE code_verifier -> code_challenge.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GoogleOidcIntegrationTest {
    static final String CLIENT_ID = "votee-test-client-id.apps.googleusercontent.com";
    static final String CLIENT_SECRET = "votee-test-client-secret";
    static final String REDIRECT_URI = "http://localhost:5173/auth/google/callback";
    static final Map<String, String> SENT = new ConcurrentHashMap<>();

    static HttpServer mockGoogle;
    static RSAKey googleKey;
    static RSAKey untrustedKey;
    static final Map<String, MockGrant> GRANTS = new ConcurrentHashMap<>();

    record MockGrant(String codeChallenge, String redirectUri, String idToken) {}

    @TestConfiguration
    static class Recorders {
        @Bean
        @Primary
        MailSender recordingMail() {
            return (to, code, validFor) -> SENT.put(to.value(), code);
        }
    }

    @BeforeAll
    static void startMockGoogle() throws Exception {
        googleKey = newRsaKey("google-kid-1");
        untrustedKey = newRsaKey("google-kid-1");
        mockGoogle = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockGoogle.createContext("/jwks", ex -> {
            byte[] body = new JWKSet(googleKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockGoogle.createContext("/token", ex -> {
            String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> form = parseForm(raw);
            String code = form.get("code");
            MockGrant grant = code == null ? null : GRANTS.get(code);
            boolean ok = grant != null
                    && CLIENT_ID.equals(form.get("client_id"))
                    && CLIENT_SECRET.equals(form.get("client_secret"))
                    && grant.redirectUri().equals(form.get("redirect_uri"))
                    && sha256Base64Url(form.getOrDefault("code_verifier", "")).equals(grant.codeChallenge());
            if (!ok) {
                byte[] err = "{\"error\":\"invalid_grant\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(400, err.length);
                ex.getResponseBody().write(err);
                ex.close();
                return;
            }
            byte[] body = ("{\"access_token\":\"goog-at\",\"token_type\":\"Bearer\",\"id_token\":\"" + grant.idToken() + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockGoogle.start();
    }

    @AfterAll
    static void stopMockGoogle() {
        if (mockGoogle != null) mockGoogle.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("votee.internal.token", () -> io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        r.add("spring.datasource.url", () -> DatabaseFixture.create("identity_oidc_test") + "?currentSchema=identity");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("votee.identity.oidc.google.enabled", () -> "true");
        r.add("votee.identity.oidc.google.client-id", () -> CLIENT_ID);
        r.add("votee.identity.oidc.google.client-secret", () -> CLIENT_SECRET);
        r.add("votee.identity.oidc.google.allowed-redirect-uris", () -> REDIRECT_URI);
        r.add("votee.identity.oidc.google.authorization-uri", () -> "http://127.0.0.1:" + mockGoogle.getAddress().getPort() + "/authorize");
        r.add("votee.identity.oidc.google.token-uri", () -> "http://127.0.0.1:" + mockGoogle.getAddress().getPort() + "/token");
        r.add("votee.identity.oidc.google.jwks-uri", () -> "http://127.0.0.1:" + mockGoogle.getAddress().getPort() + "/jwks");
    }

    @Autowired ObjectMapper mapper;
    @Autowired JdbcClient jdbc;
    @LocalServerPort int port;

    final HttpClient http = HttpClient.newHttpClient();

    record Response(int status, JsonNode body) {
        String code() {
            return body.at("/error/code").asString();
        }
    }

    Response call(String method, String path, String json, String... headers) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        for (int i = 0; i < headers.length; i += 2) req.header(headers[i], headers[i + 1]);
        if (path.startsWith("/internal/")) req.header("X-Votee-Internal-Token", io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()));
    }

    JwtVerifier remoteVerifier() {
        return new JwtVerifier(new RemoteJwkSetSource("http://localhost:" + port + "/.well-known/jwks.json",
                Duration.ofMinutes(5), Duration.ZERO), "votee-identity", "votee", Clock.systemUTC(), Duration.ofSeconds(5));
    }

    record Started(String state, String nonce, String codeChallenge) {}

    Started startFlow() throws Exception {
        Response res = call("POST", "/v1/auth/oidc/google/start", "{\"redirect_uri\":\"" + REDIRECT_URI + "\"}");
        assertThat(res.status()).isEqualTo(200);
        URI authUri = URI.create(res.body().get("authorization_url").asString());
        Map<String, String> q = parseForm(authUri.getRawQuery());
        assertThat(q.get("response_type")).isEqualTo("code");
        assertThat(q.get("code_challenge_method")).isEqualTo("S256");
        assertThat(q.get("client_id")).isEqualTo(CLIENT_ID);
        assertThat(q.get("state")).isEqualTo(res.body().get("state").asString());
        return new Started(q.get("state"), q.get("nonce"), q.get("code_challenge"));
    }

    String grantCode(Started started, String sub, String email, boolean emailVerified) throws Exception {
        return grantCode(started, signIdToken(googleKey, "https://accounts.google.com", CLIENT_ID,
                started.nonce(), sub, email, emailVerified, Instant.now().plusSeconds(300)));
    }

    String grantCode(Started started, String idToken) {
        String code = "goog-code-" + UUID.randomUUID();
        GRANTS.put(code, new MockGrant(started.codeChallenge(), REDIRECT_URI, idToken));
        return code;
    }

    @Test
    void newGoogleUserSignsInPasswordlessAndCanLaterSetPasswordViaReset() throws Exception {
        String email = "oidc-" + UUID.randomUUID() + "@gmail.com";
        String sub = "google-sub-" + UUID.randomUUID();

        Started s1 = startFlow();
        String code = grantCode(s1, sub, email, true);
        Response login = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + code + "\",\"state\":\"" + s1.state() + "\"}");
        assertThat(login.status()).isEqualTo(200);

        Caller caller = remoteVerifier().verify(login.body().get("access_token").asString());
        assertThat(caller.level()).isEqualTo(IdentityLevel.ACCOUNT);
        assertThat(caller.authMethods()).containsExactly("google_oidc");

        Response me = call("GET", "/v1/accounts/me", null, "Authorization", "Bearer " + login.body().get("access_token").asString());
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().get("email_verified").asBoolean()).isTrue();
        assertThat(me.body().get("has_password").asBoolean()).isFalse();
        assertThat(me.body().get("providers").toString()).contains("GOOGLE");

        // password login on a passwordless account fails cleanly with 401
        assertThat(call("POST", "/v1/auth/login", "{\"email\":\"" + email + "\",\"password\":\"any password 123\"}").status())
                .isEqualTo(401);

        // repeat Google login with same sub resolves the same account even if Google email changed
        Started s2 = startFlow();
        String code2 = grantCode(s2, sub, "renamed-" + email, true);
        Response again = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + code2 + "\",\"state\":\"" + s2.state() + "\"}");
        assertThat(again.status()).isEqualTo(200);
        assertThat(remoteVerifier().verify(again.body().get("access_token").asString()).subject()).isEqualTo(caller.subject());

        // passwordless Google user can establish a local password via password-reset
        SENT.remove(email);
        assertThat(call("POST", "/v1/auth/password-reset/request", "{\"email\":\"" + email + "\"}").status()).isEqualTo(202);
        String resetToken = call("POST", "/v1/auth/password-reset/verify",
                "{\"email\":\"" + email + "\",\"code\":\"" + SENT.get(email) + "\"}").body().get("reset_token").asString();
        assertThat(call("POST", "/v1/auth/password-reset/confirm",
                "{\"reset_token\":\"" + resetToken + "\",\"new_password\":\"my-new-local-password\"}").status()).isEqualTo(204);
        assertThat(call("POST", "/v1/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"my-new-local-password\"}").status()).isEqualTo(200);
    }

    @Test
    void googleLoginLinksVerifiedAccountAcrossGmailAliases() throws Exception {
        String local = "aliased" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String dotted = local.substring(0, 3) + "." + local.substring(3) + "+vote@gmail.com";
        String plain = local + "@gmail.com";

        // register & verify with alias
        Response reg = call("POST", "/v1/accounts", "{\"email\":\"" + dotted + "\",\"password\":\"initial-password-123\"}");
        assertThat(reg.status()).isEqualTo(201);
        String accountId = reg.body().get("id").asString();
        assertThat(call("POST", "/v1/accounts/email-verification",
                "{\"email\":\"" + dotted + "\",\"code\":\"" + SENT.get(dotted) + "\"}").status()).isEqualTo(204);

        // sign in with Google using canonical spelling -> links to the same account
        Started started = startFlow();
        String code = grantCode(started, "sub-" + UUID.randomUUID(), plain, true);
        Response res = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + code + "\",\"state\":\"" + started.state() + "\"}");
        assertThat(res.status()).isEqualTo(200);
        assertThat(remoteVerifier().verify(res.body().get("access_token").asString()).subject()).isEqualTo(accountId);
    }

    @Test
    void googleLoginDefeatsPreAccountTakeoverByReplacingUnverifiedSquatter() throws Exception {
        String victim = "victim-" + UUID.randomUUID() + "@gmail.com";
        String attackerPassword = "attacker-squat-password";
        Response squatter = call("POST", "/v1/accounts", "{\"email\":\"" + victim + "\",\"password\":\"" + attackerPassword + "\"}");
        assertThat(squatter.status()).isEqualTo(201);
        String squatterId = squatter.body().get("id").asString();

        Started started = startFlow();
        String code = grantCode(started, "victim-sub-" + UUID.randomUUID(), victim, true);
        Response res = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + code + "\",\"state\":\"" + started.state() + "\"}");
        assertThat(res.status()).isEqualTo(200);
        String cleanId = remoteVerifier().verify(res.body().get("access_token").asString()).subject();
        assertThat(cleanId).isNotEqualTo(squatterId);

        // attacker's password MUST NOT log into the victim's account
        assertThat(call("POST", "/v1/auth/login", "{\"email\":\"" + victim + "\",\"password\":\"" + attackerPassword + "\"}").status())
                .isEqualTo(401);
    }

    @Test
    void privilegedAccountsAreNeverSilentlyAutoLinked() throws Exception {
        String adminEmail = "admin-" + UUID.randomUUID() + "@example.com";
        Response reg = call("POST", "/v1/accounts", "{\"email\":\"" + adminEmail + "\",\"password\":\"admin-password-123\"}");
        String adminId = reg.body().get("id").asString();
        call("POST", "/v1/accounts/email-verification", "{\"email\":\"" + adminEmail + "\",\"code\":\"" + SENT.get(adminEmail) + "\"}");
        assertThat(call("PUT", "/internal/v1/accounts/" + adminId + "/access",
                "{\"identity_level\":\"VERIFIED_ACCOUNT\",\"roles\":[\"ADMIN\"]}").status()).isEqualTo(200);

        Started started = startFlow();
        String code = grantCode(started, "admin-sub-" + UUID.randomUUID(), adminEmail, true);
        Response res = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + code + "\",\"state\":\"" + started.state() + "\"}");
        assertThat(res.status()).isEqualTo(409);
        assertThat(res.code()).isEqualTo("ACCOUNT_LINK_REQUIRED");
    }

    @Test
    void googleLoginStillEnforcesEmailOtpWhenAccountRequiresIt() throws Exception {
        String email = "mfa-oidc-" + UUID.randomUUID() + "@gmail.com";
        String sub = "mfa-sub-" + UUID.randomUUID();
        Started s1 = startFlow();
        Response first = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(s1, sub, email, true) + "\",\"state\":\"" + s1.state() + "\"}");
        String bearer = "Bearer " + first.body().get("access_token").asString();
        assertThat(call("PUT", "/v1/accounts/me/email-otp", "{\"enabled\":true}", "Authorization", bearer).status()).isEqualTo(200);

        Started s2 = startFlow();
        Response challenged = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(s2, sub, email, true) + "\",\"state\":\"" + s2.state() + "\"}");
        assertThat(challenged.status()).isEqualTo(428);
        assertThat(challenged.code()).isEqualTo("EMAIL_OTP_REQUIRED");
        String ch = challenged.body().at("/challenge/challenge_token").asString();

        SENT.remove(email);
        assertThat(call("POST", "/v1/auth/email-otp/request", "{\"challenge_token\":\"" + ch + "\"}").status()).isEqualTo(202);
        Response done = call("POST", "/v1/auth/email-otp/verify",
                "{\"challenge_token\":\"" + ch + "\",\"code\":\"" + SENT.get(email) + "\"}");
        assertThat(done.status()).isEqualTo(200);
        Caller caller = remoteVerifier().verify(done.body().get("access_token").asString());
        assertThat(caller.authMethods()).containsExactly("google_oidc", "email_otp");
    }

    @Test
    void rejectsUnlistedRedirectUriBadIdTokensAndStateReplays() throws Exception {
        // redirect_uri outside allowlist
        Response badRedirect = call("POST", "/v1/auth/oidc/google/start", "{\"redirect_uri\":\"https://evil.example/cb\"}");
        assertThat(badRedirect.status()).isEqualTo(400);
        assertThat(badRedirect.code()).isEqualTo("INVALID_REDIRECT_URI");

        // unverified Google email
        Started sUnverified = startFlow();
        Response unverified = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(sUnverified, "sub-u", "unv@gmail.com", false) + "\",\"state\":\"" + sUnverified.state() + "\"}");
        assertThat(unverified.status()).isEqualTo(401);
        assertThat(unverified.code()).isEqualTo("OIDC_AUTHENTICATION_FAILED");

        // nonce mismatch
        Started sNonce = startFlow();
        String badNonceToken = signIdToken(googleKey, "https://accounts.google.com", CLIENT_ID,
                "wrong-nonce", "sub-n", "nonce@gmail.com", true, Instant.now().plusSeconds(300));
        assertThat(call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(sNonce, badNonceToken) + "\",\"state\":\"" + sNonce.state() + "\"}").code())
                .isEqualTo("OIDC_AUTHENTICATION_FAILED");

        // untrusted signature with same kid
        Started sSig = startFlow();
        String forgedToken = signIdToken(untrustedKey, "https://accounts.google.com", CLIENT_ID,
                sSig.nonce(), "sub-f", "forged@gmail.com", true, Instant.now().plusSeconds(300));
        assertThat(call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(sSig, forgedToken) + "\",\"state\":\"" + sSig.state() + "\"}").code())
                .isEqualTo("OIDC_AUTHENTICATION_FAILED");

        // wrong audience
        Started sAud = startFlow();
        String wrongAudToken = signIdToken(googleKey, "https://accounts.google.com", "another-client-id",
                sAud.nonce(), "sub-a", "aud@gmail.com", true, Instant.now().plusSeconds(300));
        assertThat(call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(sAud, wrongAudToken) + "\",\"state\":\"" + sAud.state() + "\"}").code())
                .isEqualTo("OIDC_AUTHENTICATION_FAILED");

        // parallel state replay: only one callback can consume a state
        Started sRace = startFlow();
        String raceCode = grantCode(sRace, "sub-race-" + UUID.randomUUID(), "race-" + UUID.randomUUID() + "@gmail.com", true);
        List<Integer> statuses = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                futures.add(pool.submit(() -> call("POST", "/v1/auth/oidc/google/callback",
                        "{\"code\":\"" + raceCode + "\",\"state\":\"" + sRace.state() + "\"}")));
            }
            for (var f : futures) statuses.add(f.get().status());
        }
        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 401).count()).isEqualTo(9);
    }

    @Test
    void passwordlessOidcUserMustStepUpWithEmailOtpBeforeSettingPassword() throws Exception {
        String email = "pwless-" + UUID.randomUUID() + "@gmail.com";
        String sub = "pwless-sub-" + UUID.randomUUID();
        Started s = startFlow();
        Response loggedIn = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(s, sub, email, true) + "\",\"state\":\"" + s.state() + "\"}");
        assertThat(loggedIn.status()).isEqualTo(200);
        String bearer = "Bearer " + loggedIn.body().get("access_token").asString();
        String oldRefresh = loggedIn.body().get("refresh_token").asString();

        // Passwordless account cannot set an initial password without fresh step-up Email OTP.
        Response needsOtp = call("PUT", "/v1/accounts/me/password",
                "{\"new_password\":\"initial-local-pass-1\"}", "Authorization", bearer);
        assertThat(needsOtp.status()).isEqualTo(428);
        assertThat(needsOtp.code()).isEqualTo("EMAIL_OTP_REQUIRED");

        // Complete step-up OTP -> set initial password -> old sessions revoked, local login works.
        SENT.remove(email);
        assertThat(call("POST", "/v1/accounts/me/email-otp/request", null, "Authorization", bearer).status()).isEqualTo(202);
        Response stepped = call("POST", "/v1/accounts/me/email-otp/verify",
                "{\"code\":\"" + SENT.get(email) + "\"}", "Authorization", bearer);
        String steppedBearer = "Bearer " + stepped.body().get("access_token").asString();

        assertThat(call("PUT", "/v1/accounts/me/password",
                "{\"new_password\":\"initial-local-pass-1\"}", "Authorization", steppedBearer).status()).isEqualTo(204);
        assertThat(call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + oldRefresh + "\"}").status()).isEqualTo(401);
        Response localLogin = call("POST", "/v1/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"initial-local-pass-1\"}");
        assertThat(localLogin.status()).isEqualTo(200);
        Response me = call("GET", "/v1/accounts/me", null,
                "Authorization", "Bearer " + localLogin.body().get("access_token").asString());
        assertThat(me.body().get("has_password").asBoolean()).isTrue();
        assertThat(me.body().get("providers").toString()).contains("GOOGLE");
    }

    @Test
    void manualGoogleLinkWorksForPrivilegedAccountsAndUnlinkProtectsLastAuthMethod() throws Exception {
        String adminEmail = "admin-link-" + UUID.randomUUID() + "@example.com";
        Response reg = call("POST", "/v1/accounts", "{\"email\":\"" + adminEmail + "\",\"password\":\"admin-password-123\"}");
        String adminId = reg.body().get("id").asString();
        call("POST", "/v1/accounts/email-verification",
                "{\"email\":\"" + adminEmail + "\",\"code\":\"" + SENT.get(adminEmail) + "\"}");
        assertThat(call("PUT", "/internal/v1/accounts/" + adminId + "/access",
                "{\"identity_level\":\"VERIFIED_ACCOUNT\",\"roles\":[\"ADMIN\"]}").status()).isEqualTo(200);
        Response adminLogin = call("POST", "/v1/auth/login",
                "{\"email\":\"" + adminEmail + "\",\"password\":\"admin-password-123\"}");
        String adminBearer = "Bearer " + adminLogin.body().get("access_token").asString();

        String googleSub = "admin-google-" + UUID.randomUUID();
        Started s1 = startFlow();
        String code1 = grantCode(s1, googleSub, "personal-google-" + UUID.randomUUID() + "@gmail.com", true);
        Response blocked = call("POST", "/v1/accounts/me/identities/google",
                "{\"code\":\"" + code1 + "\",\"state\":\"" + s1.state() + "\"}", "Authorization", adminBearer);
        assertThat(blocked.status()).isEqualTo(428);
        assertThat(blocked.code()).isEqualTo("EMAIL_OTP_REQUIRED");

        // Step-up Email OTP -> retry with the SAME state & code succeeds (428 did not consume OIDC state).
        SENT.remove(adminEmail);
        assertThat(call("POST", "/v1/accounts/me/email-otp/request", null, "Authorization", adminBearer).status()).isEqualTo(202);
        Response stepped = call("POST", "/v1/accounts/me/email-otp/verify",
                "{\"code\":\"" + SENT.get(adminEmail) + "\"}", "Authorization", adminBearer);
        String steppedAdminBearer = "Bearer " + stepped.body().get("access_token").asString();

        Response linked = call("POST", "/v1/accounts/me/identities/google",
                "{\"code\":\"" + code1 + "\",\"state\":\"" + s1.state() + "\"}", "Authorization", steppedAdminBearer);
        assertThat(linked.status()).isEqualTo(200);
        assertThat(linked.body().get("providers").toString()).contains("GOOGLE");

        // Idempotent re-link of the same Google subject to the same account succeeds.
        Started sIdem = startFlow();
        String codeIdem = grantCode(sIdem, googleSub, "personal-google-renamed@gmail.com", true);
        assertThat(call("POST", "/v1/accounts/me/identities/google",
                "{\"code\":\"" + codeIdem + "\",\"state\":\"" + sIdem.state() + "\"}",
                "Authorization", steppedAdminBearer).status()).isEqualTo(200);

        // Linking an already-claimed Google subject to another user fails with 409 ACCOUNT_LINK_REQUIRED.
        String otherEmail = "other-" + UUID.randomUUID() + "@gmail.com";
        Started sOther = startFlow();
        Response otherLogin = call("POST", "/v1/auth/oidc/google/callback",
                "{\"code\":\"" + grantCode(sOther, "other-sub-" + UUID.randomUUID(), otherEmail, true) + "\",\"state\":\"" + sOther.state() + "\"}");
        String otherBearer = "Bearer " + otherLogin.body().get("access_token").asString();
        SENT.remove(otherEmail);
        call("POST", "/v1/accounts/me/email-otp/request", null, "Authorization", otherBearer);
        String otherStepped = "Bearer " + call("POST", "/v1/accounts/me/email-otp/verify",
                "{\"code\":\"" + SENT.get(otherEmail) + "\"}", "Authorization", otherBearer).body().get("access_token").asString();

        Started sConflict = startFlow();
        String codeConflict = grantCode(sConflict, googleSub, "any@gmail.com", true);
        Response conflict = call("POST", "/v1/accounts/me/identities/google",
                "{\"code\":\"" + codeConflict + "\",\"state\":\"" + sConflict.state() + "\"}",
                "Authorization", otherStepped);
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.code()).isEqualTo("ACCOUNT_LINK_REQUIRED");

        // Passwordless Google user cannot unlink their sole auth provider (even after step-up Email OTP).
        Response blockedUnlink = call("DELETE", "/v1/accounts/me/identities/google", null, "Authorization", otherStepped);
        assertThat(blockedUnlink.status()).isEqualTo(409);
        assertThat(blockedUnlink.code()).isEqualTo("CANNOT_UNLINK_LAST_AUTH_METHOD");

        // Admin (who has a password) CAN unlink Google after step-up OTP; unlink is idempotent; cannot unlink without step-up.
        Response unlinkWithoutOtp = call("DELETE", "/v1/accounts/me/identities/google", null, "Authorization", adminBearer);
        assertThat(unlinkWithoutOtp.status()).isEqualTo(428);
        Response unlinked = call("DELETE", "/v1/accounts/me/identities/google", null, "Authorization", steppedAdminBearer);
        assertThat(unlinked.status()).isEqualTo(200);
        assertThat(unlinked.body().get("providers").size()).isZero();
        assertThat(call("DELETE", "/v1/accounts/me/identities/google", null, "Authorization", steppedAdminBearer).status())
                .isEqualTo(200);
    }

    private static RSAKey newRsaKey(String kid) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        var kp = gen.generateKeyPair();
        return new RSAKey.Builder((RSAPublicKey) kp.getPublic())
                .privateKey((RSAPrivateKey) kp.getPrivate())
                .keyUse(KeyUse.SIGNATURE)
                .algorithm(JWSAlgorithm.RS256)
                .keyID(kid)
                .build();
    }

    private static String signIdToken(RSAKey key, String iss, String aud, String nonce, String sub,
                                      String email, boolean emailVerified, Instant exp) throws Exception {
        var claims = new JWTClaimsSet.Builder()
                .issuer(iss).audience(aud).subject(sub)
                .issueTime(Date.from(Instant.now())).expirationTime(Date.from(exp))
                .claim("nonce", nonce).claim("email", email).claim("email_verified", emailVerified)
                .build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key.toRSAPrivateKey()));
        return jwt.serialize();
    }

    private static Map<String, String> parseForm(String raw) {
        if (raw == null || raw.isBlank()) return Map.of();
        return Arrays.stream(raw.split("&"))
                .map(p -> p.split("=", 2))
                .collect(Collectors.toMap(
                        kv -> URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                        kv -> kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "",
                        (a, b) -> b));
    }

    private static String sha256Base64Url(String v) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
