package io.votee.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.nimbusds.jose.jwk.JWKSet;

import io.votee.identity.application.port.MailSender;
import io.votee.identity.application.port.SmsSender;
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
    /** The last code delivered per address (email value or E.164 phone), captured instead of mail and SMS. */
    static final Map<String, String> SENT = new ConcurrentHashMap<>();

    @TestConfiguration
    static class Recorders {
        @Bean
        @Primary
        MailSender recordingMail() {
            return (to, code, validFor) -> SENT.put(to.value(), code);
        }

        @Bean
        @Primary
        SmsSender recordingSms() {
            return (to, code, validFor) -> SENT.put(to.value(), code);
        }
    }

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

    /** Registers and proves the mailbox, as a person following the mail would. */
    Response registerVerified(String email) throws Exception {
        Response registered = register(email);
        assertThat(registered.status()).isEqualTo(201);
        Response verified = verifyEmail(email, SENT.get(email.toLowerCase()));
        assertThat(verified.status()).as("email verification").isEqualTo(204);
        return registered;
    }

    Response verifyEmail(String email, String code) throws Exception {
        return call("POST", "/v1/accounts/email-verification", "{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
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
        Response registered = registerVerified(email.toUpperCase());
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

        // other services can check a minimum account age from the token alone (ADR-0016)
        JsonNode claims = payload(login.body().get("access_token").asString());
        long createdAt = jdbc.sql("SELECT floor(extract(epoch FROM created_at))::bigint FROM account WHERE email = :e").param("e", email)
                .query(Long.class).single();
        assertThat(claims.get("acct_created_at").asLong()).isEqualTo(createdAt);
        assertThat(payload(call("POST", "/v1/auth/guest", null).body().get("access_token").asString()).has("acct_created_at")).isFalse();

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
        registerVerified(email);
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
        registerVerified(email);
        String refresh = login(email, PASSWORD).body().get("refresh_token").asString();
        assertThat(call("POST", "/v1/auth/logout", "{\"refresh_token\":\"" + refresh + "\"}").status()).isEqualTo(204);
        assertThat(call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + refresh + "\"}").status()).isEqualTo(401);
    }

    @Test
    void refreshTokensAreStoredOnlyAsHashes() throws Exception {
        String email = email();
        registerVerified(email);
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
        registerVerified(email);
        String token = login(email, PASSWORD).body().get("access_token").asString();
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "x." + parts[2];
        assertThat(call("GET", "/v1/accounts/me", null, "Authorization", "Bearer " + tampered).status()).isEqualTo(401);
    }

    @Test
    void verificationLevelAndAdminRoleReachTokensOnRefresh() throws Exception {
        String email = email();
        String id = registerVerified(email).body().get("id").asString();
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
        registerVerified(email);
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
    void theCanonicalEmailBackfillRunsBetweenTheSqlMigrations() {
        var versions = jdbc.sql("SELECT version, type FROM flyway_schema_history WHERE success ORDER BY installed_rank")
                .query((rs, i) -> rs.getString(1) + ":" + rs.getString(2)).list();
        assertThat(versions).containsSubsequence("2:SQL", "3:JDBC", "4:SQL");
    }

    @Test
    void thereIsExactlyOneActiveSigningKey() {
        Integer active = jdbc.sql("SELECT count(*) FROM signing_key WHERE status = 'ACTIVE'").query(Integer.class).single();
        assertThat(active).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO signing_key (kid, private_key, public_key, status, created_at) VALUES ('dup', 'x', 'y', 'ACTIVE', now())
                """).update()).hasMessageContaining("signing_key_one_active");
    }

    // ---- email verification, canonical emails, disposable domains (ADR-0015) ----

    @Test
    void anAccountLogsInOnlyAfterProvingItsMailbox() throws Exception {
        String email = email();
        Response registered = register(email);
        assertThat(registered.body().get("email_verified").asBoolean()).isFalse();
        String code = SENT.get(email);
        assertThat(code).matches("\\d{6}");

        Response early = login(email, PASSWORD);
        assertThat(early.status()).isEqualTo(403);
        assertThat(early.code()).isEqualTo("EMAIL_NOT_VERIFIED");
        Response wrongPassword = login(email, "wrong password!");
        assertThat(wrongPassword.code()).as("a wrong password says nothing about verification").isEqualTo("INVALID_CREDENTIALS");

        String wrong = code.equals("000000") ? "111111" : "000000";
        assertThat(verifyEmail(email, wrong).code()).isEqualTo("INVALID_VERIFICATION_CODE");
        assertThat(verifyEmail(email(), code).code()).as("an unknown address looks like a wrong code").isEqualTo("INVALID_VERIFICATION_CODE");
        assertThat(verifyEmail(email, code).status()).isEqualTo(204);
        assertThat(verifyEmail(email, code).code()).as("a code is used once").isEqualTo("INVALID_VERIFICATION_CODE");

        assertThat(login(email, PASSWORD).status()).isEqualTo(200);
        String token = login(email, PASSWORD).body().get("access_token").asString();
        assertThat(call("GET", "/v1/accounts/me", null, "Authorization", "Bearer " + token).body().get("email_verified").asBoolean()).isTrue();
        Integer stored = jdbc.sql("SELECT count(*) FROM verification_challenge WHERE code_hash = :c").param("c", code).query(Integer.class).single();
        assertThat(stored).as("codes are stored only as hashes").isZero();
    }

    @Test
    void aCodeAcceptsAFewGuessesAndExpires() throws Exception {
        String email = email();
        register(email);
        String code = SENT.get(email);
        String wrong = code.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) assertThat(verifyEmail(email, wrong).status()).isEqualTo(400);
        assertThat(verifyEmail(email, code).code()).as("the right code after five wrong guesses").isEqualTo("INVALID_VERIFICATION_CODE");

        String other = email();
        register(other);
        jdbc.sql("""
                UPDATE verification_challenge SET expires_at = now() - interval '1 second'
                WHERE account_id = (SELECT id FROM account WHERE email = :e)
                """).param("e", other).update();
        assertThat(verifyEmail(other, SENT.get(other)).code()).isEqualTo("INVALID_VERIFICATION_CODE");
    }

    @Test
    void parallelGuessesCannotExceedTheAttemptLimit() throws Exception {
        String email = email();
        register(email);
        String wrong = SENT.get(email).equals("000000") ? "111111" : "000000";
        try (var pool = Executors.newFixedThreadPool(20)) {
            List<Future<Response>> results = new ArrayList<>();
            for (int i = 0; i < 40; i++) results.add(pool.submit(() -> verifyEmail(email, wrong)));
            for (var r : results) assertThat(r.get().status()).isEqualTo(400);
        }
        Integer attempts = jdbc.sql("""
                SELECT attempts FROM verification_challenge WHERE account_id = (SELECT id FROM account WHERE email = :e)
                """).param("e", email).query(Integer.class).single();
        assertThat(attempts).isEqualTo(5);
    }

    @Test
    void resendKeepsACooldownAndNeverRevealsAccounts() throws Exception {
        String email = email();
        register(email);
        String first = SENT.get(email);
        Response tooSoon = call("POST", "/v1/accounts/email-verification/resend", "{\"email\":\"" + email + "\"}");
        assertThat(tooSoon.status()).isEqualTo(202);
        assertThat(SENT.get(email)).as("inside the cooldown nothing is sent").isEqualTo(first);
        assertThat(call("POST", "/v1/accounts/email-verification/resend", "{\"email\":\"" + email() + "\"}").status())
                .as("an unknown address gets the same answer").isEqualTo(202);

        jdbc.sql("UPDATE verification_challenge SET created_at = created_at - interval '2 minutes' WHERE target = :e").param("e", email).update();
        SENT.remove(email);
        assertThat(call("POST", "/v1/accounts/email-verification/resend", "{\"email\":\"" + email + "\"}").status()).isEqualTo(202);
        String second = SENT.get(email);
        assertThat(second).isNotNull();
        if (!second.equals(first)) assertThat(verifyEmail(email, first).status()).as("only the newest code counts").isEqualTo(400);
        assertThat(verifyEmail(email, second).status()).isEqualTo(204);
    }

    @Test
    void aliasesOfOneMailboxAreOneAccount() throws Exception {
        String local = "fan" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String dotted = local.substring(0, 3) + "." + local.substring(3) + "+vote@gmail.com";
        String id = registerVerified(dotted).body().get("id").asString();
        assertThat(SENT).containsKey(dotted);

        Response alias = register(local + "@googlemail.com");
        assertThat(alias.status()).isEqualTo(409);
        assertThat(alias.code()).isEqualTo("EMAIL_TAKEN");
        // login with another spelling of the same mailbox reaches the same account
        Caller caller = remoteVerifier().verify(login(local.toUpperCase() + "@gmail.com", PASSWORD).body().get("access_token").asString());
        assertThat(caller.subject()).isEqualTo(id);

        // Outlook keeps dots significant: these are two mailboxes
        String outlook = local + "@outlook.com";
        assertThat(register(outlook).status()).isEqualTo(201);
        assertThat(register(local.substring(0, 3) + "." + local.substring(3) + "@outlook.com").status()).isEqualTo(201);
        assertThat(register(local + "+tag@outlook.com").code()).isEqualTo("EMAIL_TAKEN");
    }

    @Test
    void disposableDomainsCannotRegister() throws Exception {
        Response disposable = register("someone@mailinator.com");
        assertThat(disposable.status()).isEqualTo(400);
        assertThat(disposable.code()).isEqualTo("EMAIL_DOMAIN_NOT_ALLOWED");
        assertThat(register("someone@eu.mailinator.com").code()).isEqualTo("EMAIL_DOMAIN_NOT_ALLOWED");
        assertThat(register("someone@notmailinator.com").status()).isEqualTo(201);
    }

    @Test
    void anUnprovenRegistrationGivesTheMailboxBackAfterItsTtl() throws Exception {
        String email = email();
        String squatter = register(email).body().get("id").asString();
        assertThat(register(email).code()).isEqualTo("EMAIL_TAKEN");
        jdbc.sql("UPDATE account SET created_at = created_at - interval '25 hours' WHERE id = :id").param("id", UUID.fromString(squatter)).update();

        Response owner = registerVerified(email);
        assertThat(owner.body().get("id").asString()).isNotEqualTo(squatter);
        assertThat(login(email, PASSWORD).status()).isEqualTo(200);

        // a verified account is never given back
        jdbc.sql("UPDATE account SET created_at = created_at - interval '25 hours' WHERE email = :e").param("e", email).update();
        assertThat(register(email).code()).isEqualTo("EMAIL_TAKEN");
    }

    // ---- login lockout ----

    @Test
    void repeatedFailuresLockTheAccountForAWhile() throws Exception {
        String email = email();
        registerVerified(email);
        for (int i = 0; i < 5; i++) assertThat(login(email, "wrong password!").code()).isEqualTo("INVALID_CREDENTIALS");
        Response locked = login(email, PASSWORD);
        assertThat(locked.status()).as("the right password while locked").isEqualTo(401);
        assertThat(locked.code()).isEqualTo("INVALID_CREDENTIALS");

        jdbc.sql("UPDATE account SET locked_until = now() - interval '1 second' WHERE email = :e").param("e", email).update();
        assertThat(login(email, PASSWORD).status()).isEqualTo(200);
        Integer attempts = jdbc.sql("SELECT login_attempts FROM account WHERE email = :e").param("e", email).query(Integer.class).single();
        assertThat(attempts).as("a success clears the count").isZero();
        for (int i = 0; i < 4; i++) login(email, "wrong password!");
        assertThat(login(email, PASSWORD).status()).as("four failures do not lock").isEqualTo(200);
    }

    @Test
    void parallelGuessesCannotExceedTheLoginLimit() throws Exception {
        String email = email();
        registerVerified(email);
        try (var pool = Executors.newFixedThreadPool(16)) {
            List<Future<Response>> results = new ArrayList<>();
            for (int i = 0; i < 32; i++) results.add(pool.submit(() -> login(email, "wrong password!")));
            for (var r : results) assertThat(r.get().status()).isEqualTo(401);
        }
        var row = jdbc.sql("SELECT login_attempts, locked_until IS NOT NULL AS locked FROM account WHERE email = :e").param("e", email)
                .query((rs, i) -> Map.of("attempts", rs.getInt(1), "locked", rs.getBoolean(2))).single();
        assertThat(row).containsEntry("attempts", 5).containsEntry("locked", true);
    }

    // ---- phone verification ----

    String phone() {
        return "09" + String.format("%08d", Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 100_000_000L));
    }

    static String e164(String local) {
        return "+84" + local.substring(1);
    }

    String tokenFor(String email) throws Exception {
        return login(email, PASSWORD).body().get("access_token").asString();
    }

    @Test
    void aProvenPhoneMakesTheAccountVerifiedOnTheNextRefresh() throws Exception {
        String email = email();
        registerVerified(email);
        Response login = login(email, PASSWORD);
        String bearer = "Bearer " + login.body().get("access_token").asString();
        String phone = phone();

        Response sent = call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone + "\"}", "Authorization", bearer);
        assertThat(sent.status()).isEqualTo(202);
        assertThat(sent.body().get("expires_in").asLong()).isEqualTo(600);
        String code = SENT.get(e164(phone));
        assertThat(code).isNotNull();

        Response confirmed = call("POST", "/v1/accounts/me/phone/verification", "{\"code\":\"" + code + "\"}", "Authorization", bearer);
        assertThat(confirmed.status()).isEqualTo(200);
        assertThat(confirmed.body().get("identity_level").asString()).isEqualTo("VERIFIED_ACCOUNT");
        assertThat(confirmed.body().get("phone").asString()).isEqualTo("+84******" + phone.substring(7));

        Response refreshed = call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + login.body().get("refresh_token").asString() + "\"}");
        assertThat(remoteVerifier().verify(refreshed.body().get("access_token").asString()).level()).isEqualTo(IdentityLevel.VERIFIED_ACCOUNT);

        Response guest = call("POST", "/v1/auth/guest", null);
        Response asGuest = call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone() + "\"}",
                "Authorization", "Bearer " + guest.body().get("access_token").asString());
        assertThat(asGuest.status()).isEqualTo(403);
        assertThat(asGuest.code()).isEqualTo("ACCOUNT_REQUIRED");
        assertThat(call("POST", "/v1/accounts/me/phone", "{\"phone\":\"+14155550100\"}", "Authorization", bearer).code())
                .as("only Vietnamese mobile numbers").isEqualTo("INVALID_REQUEST");
    }

    @Test
    void aPhoneBelongsToOneAccountAndStaysInQuarantineAfterRelease() throws Exception {
        String owner = email();
        String other = email();
        registerVerified(owner);
        registerVerified(other);
        String ownerBearer = "Bearer " + tokenFor(owner);
        String otherBearer = "Bearer " + tokenFor(other);
        String phone = phone();

        call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone + "\"}", "Authorization", ownerBearer);
        call("POST", "/v1/accounts/me/phone/verification", "{\"code\":\"" + SENT.get(e164(phone)) + "\"}", "Authorization", ownerBearer);

        Response taken = call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone + "\"}", "Authorization", otherBearer);
        assertThat(taken.status()).isEqualTo(409);
        assertThat(taken.code()).isEqualTo("PHONE_UNAVAILABLE");

        Response removed = call("DELETE", "/v1/accounts/me/phone", null, "Authorization", ownerBearer);
        assertThat(removed.body().get("identity_level").asString()).isEqualTo("ACCOUNT");
        assertThat(removed.body().get("phone").isNull()).isTrue();
        assertThat(call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone + "\"}", "Authorization", otherBearer).code())
                .as("released, but in quarantine for other accounts").isEqualTo("PHONE_UNAVAILABLE");

        jdbc.sql("UPDATE phone_release SET released_at = now() - interval '31 days' WHERE phone = :p").param("p", e164(phone)).update();
        assertThat(call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone + "\"}", "Authorization", otherBearer).status()).isEqualTo(202);
        Response bound = call("POST", "/v1/accounts/me/phone/verification", "{\"code\":\"" + SENT.get(e164(phone)) + "\"}",
                "Authorization", otherBearer);
        assertThat(bound.body().get("identity_level").asString()).isEqualTo("VERIFIED_ACCOUNT");
    }

    @Test
    void twoAccountsRacingForOnePhoneBindItOnce() throws Exception {
        String phone = phone();
        List<String> bearers = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String email = email();
            registerVerified(email);
            String bearer = "Bearer " + tokenFor(email);
            assertThat(call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone + "\"}", "Authorization", bearer).status()).isEqualTo(202);
            bearers.add(bearer);
            codes.add(SENT.get(e164(phone)));
        }
        List<Integer> statuses = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Future<Response>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                int n = i;
                results.add(pool.submit(() -> call("POST", "/v1/accounts/me/phone/verification", "{\"code\":\"" + codes.get(n) + "\"}",
                        "Authorization", bearers.get(n))));
            }
            for (var r : results) statuses.add(r.get().status());
        }
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        Integer holders = jdbc.sql("SELECT count(*) FROM account WHERE phone = :p").param("p", e164(phone)).query(Integer.class).single();
        assertThat(holders).isEqualTo(1);
    }

    @Test
    void smsSendsAreLimitedPerAccountAndCooldown() throws Exception {
        String email = email();
        registerVerified(email);
        String bearer = "Bearer " + tokenFor(email);
        assertThat(call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone() + "\"}", "Authorization", bearer).status()).isEqualTo(202);
        Response soon = call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone() + "\"}", "Authorization", bearer);
        assertThat(soon.status()).isEqualTo(429);
        assertThat(soon.code()).isEqualTo("VERIFICATION_RATE_LIMITED");
        assertThat(Long.parseLong(soon.raw().headers().firstValue("Retry-After").orElseThrow())).isBetween(1L, 60L);

        // four more sends (cooldown skipped) reach the daily limit of five per account
        String account = jdbc.sql("SELECT id::text FROM account WHERE email = :e").param("e", email).query(String.class).single();
        for (int i = 0; i < 4; i++) {
            jdbc.sql("UPDATE verification_challenge SET created_at = created_at - interval '2 minutes' WHERE account_id = :a::uuid")
                    .param("a", account).update();
            assertThat(call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone() + "\"}", "Authorization", bearer).status()).isEqualTo(202);
        }
        jdbc.sql("UPDATE verification_challenge SET created_at = created_at - interval '2 minutes' WHERE account_id = :a::uuid")
                .param("a", account).update();
        Response daily = call("POST", "/v1/accounts/me/phone", "{\"phone\":\"" + phone() + "\"}", "Authorization", bearer);
        assertThat(daily.code()).isEqualTo("VERIFICATION_RATE_LIMITED");
        Integer sends = jdbc.sql("SELECT used FROM verification_send_usage WHERE scope_key = :k").param("k", "ACCOUNT:" + account + ":PHONE")
                .query(Integer.class).single();
        assertThat(sends).as("a refused send claims nothing").isEqualTo(5);
    }

    @Test
    void operatorsCanGrantTheAuditorRole() throws Exception {
        String email = email();
        String id = registerVerified(email).body().get("id").asString();
        assertThat(call("PUT", "/internal/v1/accounts/" + id + "/access", "{\"identity_level\":\"ACCOUNT\",\"roles\":[\"AUDITOR\"]}").status())
                .isEqualTo(200);
        assertThat(remoteVerifier().verify(login(email, PASSWORD).body().get("access_token").asString()).roles()).containsExactly("AUDITOR");
    }

    private JsonNode payload(String jwt) throws Exception {
        return mapper.readTree(java.util.Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    private String kid(String jwt) throws Exception {
        String header = new String(java.util.Base64.getUrlDecoder().decode(jwt.split("\\.")[0]));
        return mapper.readTree(header).get("kid").asString();
    }
}
