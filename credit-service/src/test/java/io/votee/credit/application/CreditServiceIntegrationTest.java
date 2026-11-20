package io.votee.credit.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import io.votee.credit.domain.exception.InsufficientCreditException;
import io.votee.credit.domain.exception.PaymentReferenceReusedException;
import io.votee.credit.domain.exception.ReservationKeyReusedException;
import io.votee.credit.domain.model.SettlementOutcome;
import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditServiceIntegrationTest {
    static final String VOTE_TOPIC = KafkaFixture.topic("vote-events");
    /** reservation_key → outcome answered by the fake Voting Core resolution endpoint. */
    static final Map<UUID, String> RESOLUTIONS = new ConcurrentHashMap<>();
    static final HttpServer VOTING = startFakeVotingCore();

    static HttpServer startFakeVotingCore() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/internal/v1/vote-attempts/", ex -> {
                String[] parts = ex.getRequestURI().getPath().split("/");
                UUID key = UUID.fromString(parts[4]);
                String outcome = RESOLUTIONS.getOrDefault(key, "DOWN");
                if (outcome.equals("DOWN")) {
                    ex.sendResponseHeaders(503, -1);
                    ex.close();
                    return;
                }
                byte[] body = ("{\"attempt_id\":\"" + key + "\",\"outcome\":\"" + outcome + "\",\"reason\":\"test\"}")
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            s.start();
            return s;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        VOTING.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DatabaseFixture.create("credit_test") + "?currentSchema=credit");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("spring.kafka.bootstrap-servers", KafkaFixture::brokers);
        r.add("votee.credit.vote-events-topic", () -> VOTE_TOPIC);
        r.add("votee.credit.voting-internal-url", () -> "http://127.0.0.1:" + VOTING.getAddress().getPort());
        r.add("votee.credit.expiry-enabled", () -> "false");
        r.add("votee.credit.recheck-delay", () -> "0s");
    }

    @Autowired GrantCreditService grants;
    @Autowired ReserveCreditService reservations;
    @Autowired SettleReservationService settlements;
    @Autowired CreditQueryService queries;
    @Autowired ReservationExpiryService expiry;
    @Autowired JdbcClient jdbc;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired ObjectMapper mapper;
    @LocalServerPort int port;

    final HttpClient http = HttpClient.newHttpClient();

    record Response(int status, JsonNode body) {}

    Response call(String method, String path, String json) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()));
    }

    String newAccount(long balance) {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, balance, "pay-" + UUID.randomUUID());
        return a;
    }

    ReserveCreditService.Result reserve(String account, long amount, long ttl) {
        return reservations.reserve(UUID.randomUUID(), account, amount, ttl);
    }

    String state(UUID reservationId) {
        return queries.reservation(reservationId).orElseThrow().state().name();
    }

    /** available/reserved must equal the ledger sums, and reserved the sum of open reservations. */
    void assertLedgerConsistent(String account) {
        var acc = queries.account(account).orElseThrow();
        var sums = jdbc.sql("SELECT coalesce(sum(available_delta),0), coalesce(sum(reserved_delta),0) FROM credit_ledger_entry WHERE account_id = :a")
                .param("a", account).query((rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}).single();
        long open = jdbc.sql("SELECT coalesce(sum(amount),0) FROM credit_reservation WHERE account_id = :a AND state = 'RESERVED'")
                .param("a", account).query(Long.class).single();
        assertThat(acc.available()).isEqualTo(sums[0]);
        assertThat(acc.reserved()).isEqualTo(sums[1]).isEqualTo(open);
    }

    @Test
    void grantsAreIdempotentByPaymentReference() {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, 500, "pay-1-" + a);
        grants.grant(a, 500, "pay-1-" + a);
        assertThat(queries.account(a).orElseThrow().available()).isEqualTo(500);
        assertThatThrownBy(() -> grants.grant(a, 999, "pay-1-" + a)).isInstanceOf(PaymentReferenceReusedException.class)
                .hasMessageContaining("different grant");
        assertLedgerConsistent(a);
    }

    @Test
    void concurrentReservationsNeverOverdraw() throws Exception {
        String a = newAccount(1000);
        try (var pool = Executors.newFixedThreadPool(16)) {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                tasks.add(() -> {
                    try {
                        reserve(a, 100, 600);
                        return true;
                    } catch (InsufficientCreditException e) {
                        return false;
                    }
                });
            }
            long ok = 0;
            for (var f : pool.invokeAll(tasks)) if (f.get()) ok++;
            assertThat(ok).isEqualTo(10);
        }
        assertThat(queries.account(a).orElseThrow().available()).isZero();
        assertLedgerConsistent(a);
    }

    @Test
    void reservationsAreIdempotentByKey() throws Exception {
        String a = newAccount(1000);
        UUID key = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<UUID>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) tasks.add(() -> reservations.reserve(key, a, 300, 600).reservation().reservationId());
            List<UUID> ids = new ArrayList<>();
            for (var f : pool.invokeAll(tasks)) ids.add(f.get());
            assertThat(ids).containsOnly(ids.getFirst());
        }
        assertThat(queries.account(a).orElseThrow().reserved()).isEqualTo(300);
        assertThatThrownBy(() -> reservations.reserve(key, a, 301, 600)).isInstanceOf(ReservationKeyReusedException.class)
                .hasMessageContaining("different account or amount");
        assertLedgerConsistent(a);
    }

    @Test
    void captureAndReleaseAreIdempotentAndExclusive() {
        String a = newAccount(1000);
        var r1 = reserve(a, 100, 600).reservation();
        var r2 = reserve(a, 200, 600).reservation();

        assertThat(settlements.capture(r1.reservationId(), "t")).isEqualTo(SettlementOutcome.APPLIED);
        assertThat(settlements.capture(r1.reservationId(), "t")).isEqualTo(SettlementOutcome.ALREADY_APPLIED);
        assertThat(settlements.release(r1.reservationId(), "t")).isEqualTo(SettlementOutcome.CONFLICT);

        assertThat(settlements.releaseByKey(r2.reservationKey(), "t")).isEqualTo(SettlementOutcome.APPLIED);
        assertThat(settlements.capture(r2.reservationId(), "t")).isEqualTo(SettlementOutcome.CONFLICT);
        assertThat(settlements.releaseByKey(UUID.randomUUID(), "t")).isEqualTo(SettlementOutcome.NOT_FOUND);

        var acc = queries.account(a).orElseThrow();
        assertThat(acc.available()).isEqualTo(900); // 1000 - 100 captured
        assertThat(acc.reserved()).isZero();
        assertLedgerConsistent(a);
    }

    @Test
    void voteEventsSettleReservationsAndPoisonGoesToDlq() throws Exception {
        String a = newAccount(1000);
        var accepted = reserve(a, 100, 600).reservation();
        var rejected = reserve(a, 50, 600).reservation();

        String voteAccepted = """
                {"event_id":"%s","event_type":"voting.VoteAccepted","schema_version":1,"aggregate_id":"v",
                 "occurred_at":"%s","payload":{"vote_id":"%s","vote_type":"PAID","reservation_id":"%s",
                 "attempt_id":"%s","credit_amount":100,"points":10,"ledger_entry_id":1}}
                """.formatted(UUID.randomUUID(), Instant.now(), UUID.randomUUID(), accepted.reservationId(), accepted.reservationKey());
        String release = """
                {"event_id":"%s","event_type":"voting.CreditReleaseRequested","schema_version":1,"aggregate_id":"x",
                 "occurred_at":"%s","payload":{"reservation_key":"%s","account_id":"%s","reason":"QUOTA_EXCEEDED"}}
                """.formatted(UUID.randomUUID(), Instant.now(), rejected.reservationKey(), a);
        String freeVote = """
                {"event_id":"%s","event_type":"voting.VoteAccepted","schema_version":1,"aggregate_id":"v",
                 "occurred_at":"%s","payload":{"vote_id":"%s","vote_type":"FREE","points":1,"ledger_entry_id":2}}
                """.formatted(UUID.randomUUID(), Instant.now(), UUID.randomUUID());
        for (String v : List.of(voteAccepted, voteAccepted, release, freeVote, "garbage", release)) {
            kafka.send(new ProducerRecord<>(VOTE_TOPIC, a, v)).get();
        }

        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline
                && !(state(accepted.reservationId()).equals("CAPTURED") && state(rejected.reservationId()).equals("RELEASED"))) {
            Thread.sleep(200);
        }
        assertThat(state(accepted.reservationId())).isEqualTo("CAPTURED");
        assertThat(state(rejected.reservationId())).isEqualTo("RELEASED");
        assertThat(queries.account(a).orElseThrow().available()).isEqualTo(900);
        assertLedgerConsistent(a);

        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KafkaFixture.brokers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "dlq-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (var consumer = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(VOTE_TOPIC + ".dlq"));
            List<String> dead = new ArrayList<>();
            long until = System.currentTimeMillis() + 20_000;
            while (dead.isEmpty() && System.currentTimeMillis() < until) {
                consumer.poll(Duration.ofMillis(500)).forEach(rec -> dead.add(rec.value()));
            }
            assertThat(dead).containsExactly("garbage");
        }
    }

    @Test
    void expiredReservationsAreOnlySettledOnADefinitiveAnswer() {
        String a = newAccount(1000);
        var capture = reserve(a, 100, 30).reservation();
        var release = reserve(a, 100, 30).reservation();
        var pending = reserve(a, 100, 30).reservation();
        var down = reserve(a, 100, 30).reservation();
        RESOLUTIONS.put(capture.reservationKey(), "CAPTURE");
        RESOLUTIONS.put(release.reservationKey(), "RELEASE");
        RESOLUTIONS.put(pending.reservationKey(), "PENDING");
        // "down" has no entry: the fake answers 503.

        jdbc.sql("UPDATE credit_reservation SET next_check_at = now() - interval '1 second' WHERE account_id = :a")
                .param("a", a).update();
        expiry.run();

        assertThat(state(capture.reservationId())).isEqualTo("CAPTURED");
        assertThat(state(release.reservationId())).isEqualTo("RELEASED");
        assertThat(state(pending.reservationId())).isEqualTo("RESERVED");
        assertThat(state(down.reservationId())).isEqualTo("RESERVED");
        assertLedgerConsistent(a);
    }

    /** The HTTP contract (fields, status codes, error codes) Voting Core and clients rely on. */
    @Test
    void httpContractIsStable() throws Exception {
        String a = "acct-" + UUID.randomUUID();
        Response granted = call("POST", "/v1/accounts/" + a + "/grants", "{\"amount\":250,\"payment_reference\":\"p-" + a + "\"}");
        assertThat(granted.status()).isEqualTo(200);
        assertThat(granted.body().get("account_id").asString()).isEqualTo(a);
        assertThat(granted.body().get("available").asLong()).isEqualTo(250);
        assertThat(granted.body().get("reserved").asLong()).isZero();

        Response reused = call("POST", "/v1/accounts/" + a + "/grants", "{\"amount\":999,\"payment_reference\":\"p-" + a + "\"}");
        assertThat(reused.status()).isEqualTo(422);
        assertThat(reused.body().at("/error/code").asString()).isEqualTo("PAYMENT_REFERENCE_REUSED");

        UUID key = UUID.randomUUID();
        String body = "{\"reservation_key\":\"" + key + "\",\"account_id\":\"" + a + "\",\"amount\":200,\"ttl_seconds\":0}";
        Response created = call("POST", "/internal/v1/reservations", body);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().get("reservation_key").asString()).isEqualTo(key.toString());
        assertThat(created.body().get("state").asString()).isEqualTo("RESERVED");
        assertThat(created.body().get("created").asBoolean()).isTrue();
        Response replay = call("POST", "/internal/v1/reservations", body);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("reservation_id")).isEqualTo(created.body().get("reservation_id"));
        assertThat(replay.body().get("created").asBoolean()).isFalse();

        Response keyReused = call("POST", "/internal/v1/reservations", body.replace("\"amount\":200", "\"amount\":201"));
        assertThat(keyReused.status()).isEqualTo(422);
        assertThat(keyReused.body().at("/error/code").asString()).isEqualTo("RESERVATION_KEY_REUSED");

        Response insufficient = call("POST", "/internal/v1/reservations",
                "{\"reservation_key\":\"" + UUID.randomUUID() + "\",\"account_id\":\"" + a + "\",\"amount\":100,\"ttl_seconds\":0}");
        assertThat(insufficient.status()).isEqualTo(409);
        assertThat(insufficient.body().at("/error/code").asString()).isEqualTo("INSUFFICIENT_CREDIT");

        Response tooLong = call("POST", "/internal/v1/reservations",
                "{\"reservation_key\":\"" + UUID.randomUUID() + "\",\"account_id\":\"" + "x".repeat(129) + "\",\"amount\":1,\"ttl_seconds\":0}");
        assertThat(tooLong.status()).isEqualTo(400);
        assertThat(tooLong.body().at("/error/code").asString()).isEqualTo("INVALID_REQUEST");

        Response ledger = call("GET", "/v1/accounts/" + a + "/ledger", null);
        assertThat(ledger.body().valueStream().map(e -> e.get("entry_type").asString()).toList())
                .containsExactly("GRANT", "RESERVE");
        assertThat(ledger.body().get(1).get("reference").asString()).isEqualTo(created.body().get("reservation_id").asString());

        assertThat(call("GET", "/internal/v1/reservations/" + UUID.randomUUID(), null).status()).isEqualTo(404);
        assertThat(call("GET", "/v1/accounts/acct-missing-" + UUID.randomUUID(), null).status()).isEqualTo(404);
        assertThat(call("GET", "/v1/accounts/" + "x".repeat(129), null).status()).isEqualTo(404);
    }
}
