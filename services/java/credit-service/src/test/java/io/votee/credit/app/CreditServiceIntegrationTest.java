package io.votee.credit.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import io.votee.platform.web.ApiException;

@SpringBootTest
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

    @Autowired CreditService credit;
    @Autowired ReservationExpiryJob expiry;
    @Autowired JdbcClient jdbc;
    @Autowired KafkaTemplate<String, String> kafka;

    String newAccount(long balance) {
        String a = "acct-" + UUID.randomUUID();
        credit.grant(a, balance, "pay-" + UUID.randomUUID());
        return a;
    }

    /** available/reserved must equal the ledger sums, and reserved the sum of open reservations. */
    void assertLedgerConsistent(String account) {
        var acc = credit.account(account).orElseThrow();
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
        credit.grant(a, 500, "pay-1-" + a);
        credit.grant(a, 500, "pay-1-" + a);
        assertThat(credit.account(a).orElseThrow().available()).isEqualTo(500);
        assertThatThrownBy(() -> credit.grant(a, 999, "pay-1-" + a)).isInstanceOf(ApiException.class)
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
                        credit.reserve(UUID.randomUUID(), a, 100, 600);
                        return true;
                    } catch (ApiException e) {
                        assertThat(e.code()).isEqualTo("INSUFFICIENT_CREDIT");
                        return false;
                    }
                });
            }
            long ok = 0;
            for (var f : pool.invokeAll(tasks)) if (f.get()) ok++;
            assertThat(ok).isEqualTo(10);
        }
        assertThat(credit.account(a).orElseThrow().available()).isZero();
        assertLedgerConsistent(a);
    }

    @Test
    void reservationsAreIdempotentByKey() throws Exception {
        String a = newAccount(1000);
        UUID key = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<UUID>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) tasks.add(() -> credit.reserve(key, a, 300, 600).reservationId());
            List<UUID> ids = new ArrayList<>();
            for (var f : pool.invokeAll(tasks)) ids.add(f.get());
            assertThat(ids).containsOnly(ids.getFirst());
        }
        assertThat(credit.account(a).orElseThrow().reserved()).isEqualTo(300);
        assertThatThrownBy(() -> credit.reserve(key, a, 301, 600)).hasMessageContaining("different account or amount");
        assertLedgerConsistent(a);
    }

    @Test
    void captureAndReleaseAreIdempotentAndExclusive() {
        String a = newAccount(1000);
        var r1 = credit.reserve(UUID.randomUUID(), a, 100, 600);
        var r2 = credit.reserve(UUID.randomUUID(), a, 200, 600);

        assertThat(credit.capture(r1.reservationId(), "t")).isEqualTo(CreditService.Outcome.APPLIED);
        assertThat(credit.capture(r1.reservationId(), "t")).isEqualTo(CreditService.Outcome.ALREADY_APPLIED);
        assertThat(credit.release(r1.reservationId(), "t")).isEqualTo(CreditService.Outcome.CONFLICT);

        assertThat(credit.releaseByKey(r2.reservationKey(), "t")).isEqualTo(CreditService.Outcome.APPLIED);
        assertThat(credit.capture(r2.reservationId(), "t")).isEqualTo(CreditService.Outcome.CONFLICT);
        assertThat(credit.releaseByKey(UUID.randomUUID(), "t")).isEqualTo(CreditService.Outcome.NOT_FOUND);

        var acc = credit.account(a).orElseThrow();
        assertThat(acc.available()).isEqualTo(900); // 1000 - 100 captured
        assertThat(acc.reserved()).isZero();
        assertLedgerConsistent(a);
    }

    @Test
    void voteEventsSettleReservationsAndPoisonGoesToDlq() throws Exception {
        String a = newAccount(1000);
        var accepted = credit.reserve(UUID.randomUUID(), a, 100, 600);
        var rejected = credit.reserve(UUID.randomUUID(), a, 50, 600);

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
                && !(credit.byId(accepted.reservationId()).orElseThrow().state().equals("CAPTURED")
                && credit.byId(rejected.reservationId()).orElseThrow().state().equals("RELEASED"))) {
            Thread.sleep(200);
        }
        assertThat(credit.byId(accepted.reservationId()).orElseThrow().state()).isEqualTo("CAPTURED");
        assertThat(credit.byId(rejected.reservationId()).orElseThrow().state()).isEqualTo("RELEASED");
        assertThat(credit.account(a).orElseThrow().available()).isEqualTo(900);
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
        var capture = credit.reserve(UUID.randomUUID(), a, 100, 30);
        var release = credit.reserve(UUID.randomUUID(), a, 100, 30);
        var pending = credit.reserve(UUID.randomUUID(), a, 100, 30);
        var down = credit.reserve(UUID.randomUUID(), a, 100, 30);
        RESOLUTIONS.put(capture.reservationKey(), "CAPTURE");
        RESOLUTIONS.put(release.reservationKey(), "RELEASE");
        RESOLUTIONS.put(pending.reservationKey(), "PENDING");
        // "down" has no entry: the fake answers 503.

        jdbc.sql("UPDATE credit_reservation SET next_check_at = now() - interval '1 second' WHERE account_id = :a")
                .param("a", a).update();
        expiry.run();

        assertThat(credit.byId(capture.reservationId()).orElseThrow().state()).isEqualTo("CAPTURED");
        assertThat(credit.byId(release.reservationId()).orElseThrow().state()).isEqualTo("RELEASED");
        assertThat(credit.byId(pending.reservationId()).orElseThrow().state()).isEqualTo("RESERVED");
        assertThat(credit.byId(down.reservationId()).orElseThrow().state()).isEqualTo("RESERVED");
        assertLedgerConsistent(a);
    }
}
