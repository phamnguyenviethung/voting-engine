package io.votee.platform.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.nimbusds.jose.jwk.JWKSet;

/**
 * Fetches the identity-service JWKS over HTTP and caches it. Verification never calls identity per
 * request: the set is re-read after {@code ttl}, or earlier (at most once per {@code minRefresh})
 * when a token names a key id that is not cached, which is how a key rotation is picked up.
 * If a refresh fails the previous set stays in use.
 *
 * <p>A read never blocks a token whose key is cached: at most one read runs at a time, in the background, and only the
 * very first read and tokens with an unknown key id wait for it. A slow identity-service therefore cannot tie up the
 * request threads of its callers. The price is that a key dropped from the JWKS is still accepted until the read after
 * {@code ttl} completes.
 */
public final class RemoteJwkSetSource implements JwkSetSource {
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(3);

    private final URI uri;
    private final Duration ttl;
    private final Duration minRefresh;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    private record Keys(JWKSet set, Instant fetchedAt) {}

    private volatile Keys cached;
    private Instant attemptedAt = Instant.MIN;   // guarded by this
    private CompletableFuture<Void> reading;     // guarded by this; null when no read runs

    public RemoteJwkSetSource(String url, Duration ttl, Duration minRefresh) {
        this.uri = URI.create(url);
        this.ttl = ttl;
        this.minRefresh = minRefresh;
    }

    @Override
    public JWKSet current() {
        Keys keys = cached;
        if (keys == null) {
            startRead().join();
            return required();
        }
        if (Instant.now().isAfter(keys.fetchedAt().plus(ttl))) readIfAllowed();
        return keys.set();
    }

    @Override
    public JWKSet refresh() {
        CompletableFuture<Void> read = readIfAllowed();
        if (read != null) read.join();
        return required();
    }

    private JWKSet required() {
        Keys keys = cached;
        if (keys == null) throw new AuthException("verification keys are unavailable");
        return keys.set();
    }

    /** The read in progress, or a new one unless the last attempt was less than {@code minRefresh} ago (then null). */
    private synchronized CompletableFuture<Void> readIfAllowed() {
        if (reading != null) return reading;
        return Instant.now().isAfter(attemptedAt.plus(minRefresh)) ? startRead() : null;
    }

    /** Starts a read, or joins the one in progress. The future always completes normally, within the read timeout. */
    private synchronized CompletableFuture<Void> startRead() {
        if (reading != null) return reading;
        attemptedAt = Instant.now();
        var done = new CompletableFuture<Void>();
        reading = done;
        http.sendAsync(HttpRequest.newBuilder(uri).timeout(READ_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString())
                .orTimeout(READ_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)   // the request timeout does not cover the body
                .whenComplete((res, error) -> finish(done, res));
        return done;
    }

    private void finish(CompletableFuture<Void> done, HttpResponse<String> res) {
        try {
            if (res != null && res.statusCode() == 200) cached = new Keys(JWKSet.parse(res.body()), Instant.now());
        } catch (ParseException e) {
            // keep the previous set
        } finally {
            synchronized (this) {
                reading = null;
            }
            done.complete(null);
        }
    }
}
