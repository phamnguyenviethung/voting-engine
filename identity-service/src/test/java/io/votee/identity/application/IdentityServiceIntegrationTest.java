package io.votee.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.nimbusds.jose.jwk.JWKSet;

import io.votee.platform.auth.AuthException;
import io.votee.platform.auth.Caller;
import io.votee.platform.auth.IdentityLevel;
import io.votee.platform.auth.JwtVerifier;
import io.votee.platform.auth.RemoteJwkSetSource;
import io.votee.platform.auth.StaticJwkSetSource;
import io.votee.platform.testing.DatabaseFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityServiceIntegrationTest {
    static final String PASSWORD = "correct horse battery";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("votee.internal.token", () -> io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        r.add("spring.datasource.url", () -> DatabaseFixture.create("identity_test") + "?currentSchema=identity");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("votee.identity.signing-key-cache", () -> "0s"); // a rotation is used for signing at once
    }

    @Autowired ObjectMapper mapper;
    @Autowired JdbcClient jdbc;
    @LocalServerPort int port;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void apiDocsListPublicOperationsWithoutATokenAndOmitInternalOnes() throws Exception {
        var res = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode paths = new ObjectMapper().readTree(res.body()).path("paths");
        assertThat(paths.propertyNames()).noneMatch(p -> p.startsWith("/internal/"));
        assertThat(paths.path("/v1/auth/login").path("post").has("security")).isFalse();
        JsonNode me = paths.path("/v1/accounts/me").path("get");
        assertThat(me.path("security").get(0).has("bearerAuth")).isTrue();
        assertThat(me.path("parameters").findValuesAsString("name"))
                .as("the verified Caller is not a request parameter").doesNotContain("caller");
    }


    @org.junit.jupiter.api.Test
    void internalEndpointsAreClosedWithoutTheServiceToken() throws Exception {
        for (String token : new String[] {null, "wrong"}) {
            var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/v1/keys/rotate")).method("POST", HttpRequest.BodyPublishers.noBody());
            if (token != null) req.header("X-Votee-Internal-Token", token);
            HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isEqualTo(401);
            assertThat(res.body()).contains("INTERNAL_TOKEN_REQUIRED");
        }
    }

    record Response(int status, JsonNode body, HttpResponse<String> raw) {
        String code() {
            return body.at("/error/code").asString();
        }
    }

    Response call(String method, String path, String json, String... headers) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        for (int i = 0; i < headers.length; i += 2) req.header(headers[i], headers[i + 1]);
        if (path.startsWith("/internal/")) req.header("X-Votee-Internal-Token", io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()), res);
    }

    String email() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    Response register(String email) throws Exception {
        return call("POST", "/v1/accounts", "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}");
    }

    Response login(String email, String password) throws Exception {
        return call("POST", "/v1/auth/login", "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
    }

    /** A verifier configured like another service: it only knows the JWKS URL. */
    JwtVerifier remoteVerifier() {
        return new JwtVerifier(new RemoteJwkSetSource("http://localhost:" + port + "/.well-known/jwks.json", Duration.ofMinutes(5),
                Duration.ZERO), "votee-identity", "votee", Clock.systemUTC(), Duration.ofSeconds(5));
    }

    JwtVerifier verifierFor(String jwksJson) {
        return new JwtVerifier(StaticJwkSetSource.parse(jwksJson), "votee-identity", "votee", Clock.systemUTC(), Duration.ofSeconds(5));
    }

    @Test
    void registeredAccountsLogInAndGetTokensOtherServicesCanVerify() throws Exception {
        String email = email();
        Response registered = register(email.toUpperCase());
        assertThat(registered.status()).isEqualTo(201);
        assertThat(registered.body().get("email").asString()).isEqualTo(email); // normalized
        assertThat(registered.body().get("identity_level").asString()).isEqualTo("ACCOUNT");
        assertThat(registered.raw().body()).doesNotContain(PASSWORD).doesNotContain("password");

        Response login = login(email, PASSWORD);
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.body().get("token_type").asString()).isEqualTo("Bearer");
        Caller caller = remoteVerifier().verify(login.body().get("access_token").asString());
        assertThat(caller.subject()).isEqualTo(registered.body().get("id").asString());
        assertThat(caller.actorType()).isEqualTo("ACCOUNT");
        assertThat(caller.level()).isEqualTo(IdentityLevel.ACCOUNT);
        assertThat(caller.roles()).isEmpty();

        Response me = call("GET", "/v1/accounts/me", null, "Authorization", "Bearer " + login.body().get("access_token").asString());
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().get("email").asString()).isEqualTo(email);
    }

    @Test
    void registrationAndLoginRejectBadInput() throws Exception {
        String email = email();
        assertThat(register(email).status()).isEqualTo(201);
        Response again = register(email.toUpperCase());
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.code()).isEqualTo("EMAIL_TAKEN");

        assertThat(call("POST", "/v1/accounts", "{\"email\":\"" + email() + "\",\"password\":\"short\"}").code()).isEqualTo("INVALID_REQUEST");
        assertThat(call("POST", "/v1/accounts", "{\"email\":\"not-an-email\",\"password\":\"" + PASSWORD + "\"}").status()).isEqualTo(400);

        Response wrong = login(email, "wrong password!");
        Response unknown = login(email(), PASSWORD);
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(wrong.code()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(unknown.code()).isEqualTo("INVALID_CREDENTIALS"); // an unknown email is not distinguishable
    }

    @Test
    void refreshTokensAreSingleUseAndReplayRevokesTheFamily() throws Exception {
        String email = email();
        register(email);
        String first = login(email, PASSWORD).body().get("refresh_token").asString();

        Response rotated = call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + first + "\"}");
        assertThat(rotated.status()).isEqualTo(200);
        String second = rotated.body().get("refresh_token").asString();
        assertThat(second).isNotEqualTo(first);

        Response replay = call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + first + "\"}");
        assertThat(replay.status()).isEqualTo(401);
        assertThat(replay.code()).isEqualTo("INVALID_REFRESH_TOKEN");

        // the replay of a spent token means it leaked: the newer token of the family is dead too
        assertThat(call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + second + "\"}").status()).isEqualTo(401);
        assertThat(call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"rt_unknown\"}").status()).isEqualTo(401);
    }

    @Test
    void logoutRevokesTheRefreshToken() throws Exception {
        String email = email();
        register(email);
        String refresh = login(email, PASSWORD).body().get("refresh_token").asString();
        assertThat(call("POST", "/v1/auth/logout", "{\"refresh_token\":\"" + refresh + "\"}").status()).isEqualTo(204);
        assertThat(call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + refresh + "\"}").status()).isEqualTo(401);
    }

    @Test
    void refreshTokensAreStoredOnlyAsHashes() throws Exception {
        String email = email();
        register(email);
        String refresh = login(email, PASSWORD).body().get("refresh_token").asString();
        Integer plain = jdbc.sql("SELECT count(*) FROM refresh_token WHERE token_hash = :t").param("t", refresh).query(Integer.class).single();
        assertThat(plain).isZero();
    }

    @Test
    void guestsGetAnHttpOnlyCookieAndKeepTheirIdentity() throws Exception {
        Response first = call("POST", "/v1/auth/guest", null);
        assertThat(first.status()).isEqualTo(200);
        String cookie = first.raw().headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(cookie).startsWith("votee_guest=g_").contains("HttpOnly").contains("SameSite=Lax");
        assertThat(first.body().get("refresh_token").isNull()).isTrue();
        Caller guest = remoteVerifier().verify(first.body().get("access_token").asString());
        assertThat(guest.actorType()).isEqualTo("GUEST");
        assertThat(guest.level()).isEqualTo(IdentityLevel.GUEST);
        assertThat(guest.subject()).startsWith("g_");

        String id = cookie.substring("votee_guest=".length(), cookie.indexOf(';'));
        Response again = call("POST", "/v1/auth/guest", null, "Cookie", "votee_guest=" + id);
        assertThat(remoteVerifier().verify(again.body().get("access_token").asString()).subject()).isEqualTo(guest.subject());

        // a cookie naming a guest we never issued is not trusted: it gets a fresh identity
        String forged = "g_" + "A".repeat(22);
        Response other = call("POST", "/v1/auth/guest", null, "Cookie", "votee_guest=" + forged);
        assertThat(remoteVerifier().verify(other.body().get("access_token").asString()).subject()).isNotEqualTo(forged);

        Response me = call("GET", "/v1/accounts/me", null, "Authorization", "Bearer " + first.body().get("access_token").asString());
        assertThat(me.body().get("actor_type").asString()).isEqualTo("GUEST");
    }

    @Test
    void protectedEndpointsRejectMissingAndBadTokens() throws Exception {
        assertThat(call("GET", "/v1/accounts/me", null).status()).isEqualTo(401);
        assertThat(call("GET", "/v1/accounts/me", null).code()).isEqualTo("UNAUTHENTICATED");
        assertThat(call("GET", "/v1/accounts/me", null, "Authorization", "Bearer garbage").status()).isEqualTo(401);
        String email = email();
        register(email);
        String token = login(email, PASSWORD).body().get("access_token").asString();
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "x." + parts[2];
        assertThat(call("GET", "/v1/accounts/me", null, "Authorization", "Bearer " + tampered).status()).isEqualTo(401);
    }

    @Test
    void verificationLevelAndAdminRoleReachTokensOnRefresh() throws Exception {
        String email = email();
        String id = register(email).body().get("id").asString();
        Response login = login(email, PASSWORD);
        String oldAccess = login.body().get("access_token").asString();

        Response updated = call("PUT", "/internal/v1/accounts/" + id + "/access", "{\"identity_level\":\"VERIFIED_ACCOUNT\",\"roles\":[\"ADMIN\"]}");
        assertThat(updated.status()).isEqualTo(200);

        // an existing token keeps its claims until it expires or is refreshed
        assertThat(remoteVerifier().verify(oldAccess).level()).isEqualTo(IdentityLevel.ACCOUNT);
        Response refreshed = call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + login.body().get("refresh_token").asString() + "\"}");
        Caller caller = remoteVerifier().verify(refreshed.body().get("access_token").asString());
        assertThat(caller.level()).isEqualTo(IdentityLevel.VERIFIED_ACCOUNT);
        assertThat(caller.isAdmin()).isTrue();

        assertThat(call("PUT", "/internal/v1/accounts/" + id + "/access", "{\"identity_level\":\"GUEST\"}").status()).isEqualTo(400);
        assertThat(call("PUT", "/internal/v1/accounts/" + UUID.randomUUID() + "/access", "{\"identity_level\":\"ACCOUNT\"}").status()).isEqualTo(404);
    }

    @Test
    void keyRotationKeepsOldTokensValidAndPublishesTheNewKey() throws Exception {
        String email = email();
        register(email);
        String before = login(email, PASSWORD).body().get("access_token").asString();
        String kidBefore = kid(before);
        JwtVerifier verifier = remoteVerifier();
        assertThat(verifier.verify(before).subject()).isNotBlank();

        String rotatedKid = call("POST", "/internal/v1/keys/rotate", null).body().get("kid").asString();
        String after = login(email, PASSWORD).body().get("access_token").asString();
        assertThat(kid(after)).isEqualTo(rotatedKid).isNotEqualTo(kidBefore);

        // both keys are published during the overlap, so old and new tokens verify; a verifier that
        // only knew the old key learns the new one from the JWKS when it sees the unknown key id
        JWKSet published = JWKSet.parse(call("GET", "/.well-known/jwks.json", null).raw().body());
        assertThat(published.getKeys()).extracting(k -> k.getKeyID()).contains(kidBefore, rotatedKid);
        assertThat(verifier.verify(before).subject()).isNotBlank();
        assertThat(verifier.verify(after).subject()).isNotBlank();
        assertThat(published.getKeys()).allSatisfy(k -> assertThat(k.isPrivate()).isFalse());

        // once the overlap has passed the retired key is dropped and its tokens stop verifying
        jdbc.sql("UPDATE signing_key SET valid_until = now() - interval '1 second' WHERE kid = :k").param("k", kidBefore).update();
        String jwks = call("GET", "/.well-known/jwks.json", null).raw().body();
        assertThat(JWKSet.parse(jwks).getKeys()).extracting(k -> k.getKeyID()).containsExactly(rotatedKid);
        assertThatThrownBy(() -> verifierFor(jwks).verify(before)).isInstanceOf(AuthException.class).hasMessageContaining("unknown signing key");
        assertThat(verifierFor(jwks).verify(after).subject()).isNotBlank();
    }

    @Test
    void thereIsExactlyOneActiveSigningKey() {
        Integer active = jdbc.sql("SELECT count(*) FROM signing_key WHERE status = 'ACTIVE'").query(Integer.class).single();
        assertThat(active).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO signing_key (kid, private_key, public_key, status, created_at) VALUES ('dup', 'x', 'y', 'ACTIVE', now())
                """).update()).hasMessageContaining("signing_key_one_active");
    }

    private String kid(String jwt) throws Exception {
        String header = new String(java.util.Base64.getUrlDecoder().decode(jwt.split("\\.")[0]));
        return mapper.readTree(header).get("kid").asString();
    }
}
