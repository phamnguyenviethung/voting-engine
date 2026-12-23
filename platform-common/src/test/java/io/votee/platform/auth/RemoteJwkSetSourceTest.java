package io.votee.platform.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.jwk.JWKSet;
import com.sun.net.httpserver.HttpServer;

import io.votee.platform.testing.TestTokens;

class RemoteJwkSetSourceTest {
    final AtomicInteger reads = new AtomicInteger();
    final CountDownLatch release = new CountDownLatch(1);
    volatile boolean hang;
    volatile String body = new TestTokens("k1").jwks();
    HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/jwks", exchange -> {
            reads.incrementAndGet();
            if (hang) {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        release.countDown();
        server.stop(0);
    }

    RemoteJwkSetSource source(Duration ttl, Duration minRefresh) {
        return new RemoteJwkSetSource("http://localhost:" + server.getAddress().getPort() + "/jwks", ttl, minRefresh);
    }

    @Test
    void cachedKeysAreServedWithoutWaitingWhileIdentityHangs() {
        var source = source(Duration.ZERO, Duration.ZERO);
        assertThat(source.current().getKeyByKeyId("k1")).isNotNull();

        hang = true;
        Instant start = Instant.now();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = new ArrayList<CompletableFuture<JWKSet>>();
            for (int i = 0; i < 20; i++) calls.add(CompletableFuture.supplyAsync(source::current, pool));
            for (var call : calls) assertThat(call.join().getKeyByKeyId("k1")).isNotNull();
        }
        assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(1));
        assertThat(reads.get()).as("one read at a time").isLessThanOrEqualTo(2);
    }

    @Test
    void anUnknownKeyWaitsForTheReadThatBringsTheRotatedKey() {
        var source = source(Duration.ofMinutes(5), Duration.ZERO);
        source.current();
        body = new TestTokens("k2").jwks();

        assertThat(source.current().getKeyByKeyId("k2")).isNull();
        assertThat(source.refresh().getKeyByKeyId("k2")).isNotNull();
    }

    @Test
    void unknownKeysCostOneReadPerRefreshFloor() {
        var source = source(Duration.ofMinutes(5), Duration.ofMinutes(1));
        source.current();
        for (int i = 0; i < 20; i++) source.refresh();
        assertThat(reads.get()).isEqualTo(1);
    }

    @Test
    void theLastKeysStayInUseWhenIdentityIsDownAndNoneMeansUnavailable() {
        var source = source(Duration.ZERO, Duration.ZERO);
        source.current();
        var empty = source(Duration.ZERO, Duration.ZERO);
        server.stop(0);

        assertThat(source.refresh().getKeyByKeyId("k1")).isNotNull();
        assertThatThrownBy(empty::current).isInstanceOf(AuthException.class).hasMessageContaining("unavailable");
    }
}
