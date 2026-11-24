package io.votee.platform.auth;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;

import com.nimbusds.jose.jwk.JWKSet;

/**
 * Fetches the identity-service JWKS over HTTP and caches it. Verification never calls identity per
 * request: the set is re-read after {@code ttl}, or earlier (at most once per {@code minRefresh})
 * when a token names a key id that is not cached, which is how a key rotation is picked up.
 * If a refresh fails the previous set stays in use.
 */
public final class RemoteJwkSetSource implements JwkSetSource {
    private final URI uri;
    private final Duration ttl;
    private final Duration minRefresh;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    private JWKSet cached;
    private Instant fetchedAt = Instant.MIN;
    private Instant attemptedAt = Instant.MIN;

    public RemoteJwkSetSource(String url, Duration ttl, Duration minRefresh) {
        this.uri = URI.create(url);
        this.ttl = ttl;
        this.minRefresh = minRefresh;
    }

    @Override
    public synchronized JWKSet current() {
        if (cached == null || Instant.now().isAfter(fetchedAt.plus(ttl))) {
            fetch();
        }
        if (cached == null) throw new AuthException("verification keys are unavailable");
        return cached;
    }

    @Override
    public synchronized JWKSet refresh() {
        if (Instant.now().isAfter(attemptedAt.plus(minRefresh))) {
            fetch();
        }
        if (cached == null) throw new AuthException("verification keys are unavailable");
        return cached;
    }

    private void fetch() {
        attemptedAt = Instant.now();
        try {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) {
                cached = JWKSet.parse(res.body());
                fetchedAt = Instant.now();
            }
        } catch (IOException | ParseException e) {
            // keep the previous set
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
