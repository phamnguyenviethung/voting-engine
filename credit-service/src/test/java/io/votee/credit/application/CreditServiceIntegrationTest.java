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

import io.votee.credit.domain.exception.GrantNotFoundException;
import io.votee.credit.domain.exception.InsufficientCreditException;
import io.votee.credit.domain.exception.PaymentReferenceReusedException;
import io.votee.credit.domain.exception.ReservationKeyReusedException;
import io.votee.credit.domain.model.SettlementOutcome;
import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import io.votee.platform.testing.TestTokens;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditServiceIntegrationTest {
    static final TestTokens TOKENS = new TestTokens();
    static final String VOTE_TOPIC = KafkaFixture.topic("vote-events");
    static final String PAYMENT_TOPIC = KafkaFixture.topic("payment-events");
    /** reservation_key → outcome answered by the fake Voting Core resolution endpoint. */
    static final Map<UUID, String> RESOLUTIONS = new ConcurrentHashMap<>();
    static final HttpServer VOTING = startFakeVotingCore();

    static HttpServer startFakeVotingCore() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/internal/v1/vote-attempts/", ex -> {
                if (!io.votee.platform.testing.TestTokens.INTERNAL_TOKEN.equals(ex.getRequestHeaders().getFirst("X-Votee-Internal-Token"))) {
                    ex.sendResponseHeaders(401, -1);
                    ex.close();
                    return;
                }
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
        r.add("votee.internal.token", () -> io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        r.add("spring.datasource.url", () -> DatabaseFixture.create("credit_test") + "?currentSchema=credit");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("spring.kafka.bootstrap-servers", KafkaFixture::brokers);
        r.add("votee.credit.vote-events-topic", () -> VOTE_TOPIC);
        r.add("votee.credit.payment-events-topic", () -> PAYMENT_TOPIC);
        r.add("votee.credit.voting-internal-url", () -> "http://127.0.0.1:" + VOTING.getAddress().getPort());
        r.add("votee.credit.expiry-enabled", () -> "false");
        r.add("votee.credit.recheck-delay", () -> "0s");
        r.add("votee.auth.jwks", TOKENS::jwks);
    }

    static final UUID CAMPAIGN = UUID.randomUUID();
    static final String C = CAMPAIGN.toString();

    @Autowired GrantCreditService grants;
    @Autowired RefundCreditService refunds;
    @Autowired ReserveCreditService reservations;
    @Autowired SettleReservationService settlements;
    @Autowired CreditQueryService queries;
    @Autowired ReservationExpiryService expiry;
    @Autowired JdbcClient jdbc;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired ObjectMapper mapper;
    @LocalServerPort int port;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void apiDocsListPublicOperationsAndOmitInternalOnes() throws Exception {
        var res = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode paths = new ObjectMapper().readTree(res.body()).path("paths");
        assertThat(paths.propertyNames()).noneMatch(p -> p.startsWith("/internal/"));
        assertThat(paths.has("/v1/accounts/{accountId}/campaigns/{campaignId}")).isTrue();
    }


    @org.junit.jupiter.api.Test
    void internalEndpointsAreClosedWithoutTheServiceToken() throws Exception {
        for (String token : new String[] {null, "wrong"}) {
            var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/v1/reservations/00000000-0000-0000-0000-000000000000")).method("GET", HttpRequest.BodyPublishers.noBody());
            if (token != null) req.header("X-Votee-Internal-Token", token);
            HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isEqualTo(401);
            assertThat(res.body()).contains("INTERNAL_TOKEN_REQUIRED");
        }
    }

    /** Spring routes these to /internal/**, so an account token must not be enough to get there. */
    @Test
    void encodedInternalPathsNeedTheServiceTokenToo() throws Exception {
        for (String prefix : List.of("/%69nternal", "/internal;x", "/%49nternal/../internal")) {
            var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + prefix + "/v1/reservations/" + UUID.randomUUID()))
                    .header("Authorization", "Bearer " + TOKENS.account("someone")).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).as(prefix).isEqualTo(401);
            assertThat(res.body()).as(prefix).contains("INTERNAL_TOKEN_REQUIRED");
        }
    }

    @Test
    void aBalanceAndItsLedgerAreReadableByTheirOwnerOnly() throws Exception {
        String owner = newAccount(100);
        String balance = "/v1/accounts/" + owner + "/campaigns/" + C;
        for (String path : List.of(balance, balance + "/ledger")) {
            assertThat(statusOf(path, null)).as(path).isEqualTo(401);
            assertThat(statusOf(path, TOKENS.account("acct-other"))).as(path).isEqualTo(404);
            assertThat(statusOf(path, TOKENS.admin("acct-admin"))).as(path).isEqualTo(404);
            assertThat(statusOf(path, TOKENS.account(owner))).as(path).isEqualTo(200);
        }
    }

    int statusOf(String path, String token) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (token != null) req.header("Authorization", "Bearer " + token);
        return http.send(req.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    record Response(int status, JsonNode body) {}

    Response call(String method, String path, String json) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (path.startsWith("/internal/")) req.header("X-Votee-Internal-Token", io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        // account paths are called as their owner; ownership itself is tested on its own
        if (path.startsWith("/v1/accounts/")) req.header("Authorization", "Bearer " + TOKENS.account(path.split("/")[3]));
        HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()));
    }

    String newAccount(long balance) {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, balance, "pay-" + UUID.randomUUID());
        return a;
    }

    ReserveCreditService.Result reserve(String account, long amount, long ttl) {
        return reservations.reserve(UUID.randomUUID(), account, CAMPAIGN, amount, ttl);
    }

    String state(UUID reservationId) {
        return queries.reservation(reservationId).orElseThrow().state().name();
    }

    /** available/reserved must equal the ledger sums, and reserved the sum of open reservations. */
    void assertLedgerConsistent(String account) {
        assertLedgerConsistent(account, CAMPAIGN);
    }

    void assertLedgerConsistent(String account, UUID campaign) {
        var acc = queries.account(account, campaign.toString()).orElseThrow();
        var sums = jdbc.sql("SELECT coalesce(sum(available_delta),0), coalesce(sum(reserved_delta),0) FROM credit_ledger_entry WHERE account_id = :a AND campaign_id = :c")
                .param("a", account).param("c", campaign).query((rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}).single();
        long open = jdbc.sql("SELECT coalesce(sum(amount),0) FROM credit_reservation WHERE account_id = :a AND campaign_id = :c AND state = 'RESERVED'")
                .param("a", account).param("c", campaign).query(Long.class).single();
        assertThat(acc.available()).isEqualTo(sums[0]);
        assertThat(acc.reserved()).isEqualTo(sums[1]).isEqualTo(open);
    }

    @Test
    void grantsAreIdempotentByPaymentReference() {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, 500, "pay-1-" + a);
        grants.grant(a, CAMPAIGN, 500, "pay-1-" + a);
        assertThat(queries.account(a, C).orElseThrow().available()).isEqualTo(500);
        assertThatThrownBy(() -> grants.grant(a, CAMPAIGN, 999, "pay-1-" + a)).isInstanceOf(PaymentReferenceReusedException.class)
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
        assertThat(queries.account(a, C).orElseThrow().available()).isZero();
        assertLedgerConsistent(a);
    }

    @Test
    void reservationsAreIdempotentByKey() throws Exception {
        String a = newAccount(1000);
        UUID key = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<UUID>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) tasks.add(() -> reservations.reserve(key, a, CAMPAIGN, 300, 600).reservation().reservationId());
            List<UUID> ids = new ArrayList<>();
            for (var f : pool.invokeAll(tasks)) ids.add(f.get());
            assertThat(ids).containsOnly(ids.getFirst());
        }
        assertThat(queries.account(a, C).orElseThrow().reserved()).isEqualTo(300);
        assertThatThrownBy(() -> reservations.reserve(key, a, CAMPAIGN, 301, 600)).isInstanceOf(ReservationKeyReusedException.class)
                .hasMessageContaining("different account, campaign or amount");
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

        var acc = queries.account(a, C).orElseThrow();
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
        assertThat(queries.account(a, C).orElseThrow().available()).isEqualTo(900);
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

    UUID otherCampaign() {
        return UUID.randomUUID();
    }

    /** Spends in campaign A never affect campaign B, even for the same account. */
    @Test
    void balancesAreIsolatedPerCampaign() {
        String a = "acct-" + UUID.randomUUID();
        UUID b = otherCampaign();
        grants.grant(a, CAMPAIGN, 500, "pay-A-" + a);
        grants.grant(a, b, 300, "pay-B-" + a);

        var held = reservations.reserve(UUID.randomUUID(), a, CAMPAIGN, 500, 600).reservation();
        assertThatThrownBy(() -> reservations.reserve(UUID.randomUUID(), a, CAMPAIGN, 1, 600))
                .isInstanceOf(InsufficientCreditException.class);
        // campaign B's credit cannot pay for campaign A, and is untouched
        assertThat(queries.account(a, b.toString()).orElseThrow().available()).isEqualTo(300);
        assertThat(queries.account(a, b.toString()).orElseThrow().reserved()).isZero();

        assertThat(settlements.capture(held.reservationId(), "t")).isEqualTo(SettlementOutcome.APPLIED);
        assertThat(queries.account(a, C).orElseThrow().available()).isZero();
        assertThat(queries.account(a, b.toString()).orElseThrow().available()).isEqualTo(300);

        assertThatThrownBy(() -> reservations.reserve(UUID.randomUUID(), a, b, 301, 600))
                .isInstanceOf(InsufficientCreditException.class);
        reservations.reserve(UUID.randomUUID(), a, b, 300, 600);
        assertThat(queries.account(a, C).orElseThrow().available()).isZero();
        assertThat(queries.ledger(a, C)).hasSize(3); // GRANT, RESERVE, CAPTURE: nothing from B
        assertThat(queries.ledger(a, b.toString())).hasSize(2); // GRANT, RESERVE
        assertLedgerConsistent(a, CAMPAIGN);
        assertLedgerConsistent(a, b);
    }

    @Test
    void aPaymentReferenceCannotBeReusedInAnotherCampaign() {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, 100, "pay-" + a);
        assertThatThrownBy(() -> grants.grant(a, otherCampaign(), 100, "pay-" + a))
                .isInstanceOf(PaymentReferenceReusedException.class);
        assertThat(queries.account(a, C).orElseThrow().available()).isEqualTo(100);
    }

    @Test
    void concurrentReservationsNeverOverdrawEitherCampaign() throws Exception {
        String a = "acct-" + UUID.randomUUID();
        UUID b = otherCampaign();
        grants.grant(a, CAMPAIGN, 1000, "pay-A-" + a);
        grants.grant(a, b, 500, "pay-B-" + a);
        try (var pool = Executors.newFixedThreadPool(16)) {
            List<Callable<UUID>> tasks = new ArrayList<>();
            for (int i = 0; i < 60; i++) {
                UUID campaign = i % 2 == 0 ? CAMPAIGN : b;
                tasks.add(() -> {
                    try {
                        reservations.reserve(UUID.randomUUID(), a, campaign, 100, 600);
                        return campaign;
                    } catch (InsufficientCreditException e) {
                        return null;
                    }
                });
            }
            List<UUID> ok = new ArrayList<>();
            for (var f : pool.invokeAll(tasks)) if (f.get() != null) ok.add(f.get());
            assertThat(ok.stream().filter(CAMPAIGN::equals).count()).isEqualTo(10);
            assertThat(ok.stream().filter(b::equals).count()).isEqualTo(5);
        }
        assertThat(queries.account(a, C).orElseThrow().available()).isZero();
        assertThat(queries.account(a, b.toString()).orElseThrow().available()).isZero();
        assertLedgerConsistent(a, CAMPAIGN);
        assertLedgerConsistent(a, b);
    }

    /** A refund takes back at most the order's credits and only what is still available. */
    @Test
    void refundNeverExceedsTheAvailableBalance() {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, 500, "order-" + a);
        var held = reservations.reserve(UUID.randomUUID(), a, CAMPAIGN, 300, 600).reservation();

        var refund = refunds.refund("order-" + a);
        assertThat(refund.granted()).isEqualTo(500);
        assertThat(refund.refunded()).isEqualTo(200); // 500 granted, 300 reserved: only 200 is available
        assertThat(refund.created()).isTrue();
        var acc = queries.account(a, C).orElseThrow();
        assertThat(acc.available()).isZero();
        assertThat(acc.reserved()).isEqualTo(300); // reserved credit is not refundable
        assertLedgerConsistent(a);

        // the order has one refund decision: asking again, or after credit is released, changes nothing
        settlements.release(held.reservationId(), "t");
        var again = refunds.refund("order-" + a);
        assertThat(again.created()).isFalse();
        assertThat(again.refunded()).isEqualTo(200);
        assertThat(queries.account(a, C).orElseThrow().available()).isEqualTo(300);
        assertLedgerConsistent(a);
    }

    @Test
    void refundOfFullySpentCreditIsZeroAndRecorded() {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, 100, "order-" + a);
        var r = reservations.reserve(UUID.randomUUID(), a, CAMPAIGN, 100, 600).reservation();
        settlements.capture(r.reservationId(), "t");

        var refund = refunds.refund("order-" + a);
        assertThat(refund.refunded()).isZero();
        assertThat(refund.created()).isTrue();
        assertThat(refunds.refund("order-" + a).created()).isFalse();
        assertThat(queries.ledger(a, C)).extracting(e -> e.type().name()).containsExactly("GRANT", "RESERVE", "CAPTURE", "REFUND");
        assertLedgerConsistent(a);
    }

    @Test
    void refundIsLimitedToTheOrdersOwnCredits() {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, 300, "order-1-" + a);
        grants.grant(a, CAMPAIGN, 200, "order-2-" + a);

        assertThat(refunds.refund("order-1-" + a).refunded()).isEqualTo(300);
        assertThat(queries.account(a, C).orElseThrow().available()).isEqualTo(200);
        assertLedgerConsistent(a);
    }

    @Test
    void concurrentRefundsOfOneOrderDebitOnce() throws Exception {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, 400, "order-" + a);
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<RefundCreditService.Result>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) tasks.add(() -> refunds.refund("order-" + a));
            long created = 0;
            for (var f : pool.invokeAll(tasks)) {
                var result = f.get();
                assertThat(result.refunded()).isEqualTo(400);
                if (result.created()) created++;
            }
            assertThat(created).isEqualTo(1);
        }
        assertThat(queries.account(a, C).orElseThrow().available()).isZero();
        assertLedgerConsistent(a);
    }

    @Test
    void refundWithoutAGrantIsRejected() {
        assertThatThrownBy(() -> refunds.refund("order-unknown-" + UUID.randomUUID()))
                .isInstanceOf(GrantNotFoundException.class);
    }

    /** Concurrent refunds and reservations on one balance never drive it below zero. */
    @Test
    void refundsAndReservationsRaceWithoutOverdraw() throws Exception {
        String a = "acct-" + UUID.randomUUID();
        grants.grant(a, CAMPAIGN, 1000, "order-" + a);
        try (var pool = Executors.newFixedThreadPool(16)) {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            tasks.add(() -> {
                refunds.refund("order-" + a);
                return true;
            });
            for (int i = 0; i < 30; i++) {
                tasks.add(() -> {
                    try {
                        reservations.reserve(UUID.randomUUID(), a, CAMPAIGN, 100, 600);
                        return true;
                    } catch (InsufficientCreditException e) {
                        return false;
                    }
                });
            }
            for (var f : pool.invokeAll(tasks)) f.get();
        }
        var acc = queries.account(a, C).orElseThrow();
        assertThat(acc.available()).isGreaterThanOrEqualTo(0);
        assertThat(acc.available() + acc.reserved() + refundedOf(a)).isEqualTo(1000);
        assertLedgerConsistent(a);
    }

    long refundedOf(String account) {
        return jdbc.sql("SELECT coalesce(-sum(available_delta),0) FROM credit_ledger_entry WHERE account_id = :a AND entry_type = 'REFUND'")
                .param("a", account).query(Long.class).single();
    }

    String paymentConfirmed(String order, String account, UUID campaign, long credits) {
        return """
                {"event_id":"%s","event_type":"payment.PaymentConfirmed","schema_version":1,"aggregate_id":"%s",
                 "occurred_at":"%s","payload":{"order_id":"%s","account_id":"%s","campaign_id":"%s","credits":%d,
                 "amount":99000,"currency":"VND"}}
                """.formatted(UUID.randomUUID(), order, Instant.now(), order, account, campaign, credits);
    }

    void awaitBalance(String account, UUID campaign, long available) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline
                && queries.account(account, campaign.toString()).map(x -> x.available() != available).orElse(true)) {
            Thread.sleep(200);
        }
        assertThat(queries.account(account, campaign.toString()).orElseThrow().available()).isEqualTo(available);
    }

    /** PaymentConfirmed is the only source of credit: delivery is at least once, so a redelivery must not grant twice. */
    @Test
    void paymentConfirmedGrantsCreditOnceToTheOrdersCampaign() throws Exception {
        String account = "acct-" + UUID.randomUUID();
        UUID other = otherCampaign();
        String order = UUID.randomUUID().toString();
        String event = paymentConfirmed(order, account, CAMPAIGN, 1000);

        // delivered three times, plus a second order for another campaign as a marker that the first is done
        String marker = UUID.randomUUID().toString();
        for (String v : List.of(event, event, paymentConfirmed(order, account, CAMPAIGN, 1000), paymentConfirmed(marker, account, other, 70))) {
            kafka.send(new ProducerRecord<>(PAYMENT_TOPIC, CAMPAIGN.toString(), v)).get();
        }
        awaitBalance(account, other, 70);
        assertThat(queries.account(account, C).orElseThrow().available()).isEqualTo(1000);
        assertThat(queries.ledger(account, C)).extracting(e -> e.type().name() + ":" + e.reference()).containsExactly("GRANT:payment:" + order);
        assertLedgerConsistent(account, CAMPAIGN);
        assertLedgerConsistent(account, other);

        // the credit can be refunded again through the order id
        assertThat(refunds.refund(order).refunded()).isEqualTo(1000);
    }

    @Test
    void anUnappliablePaymentEventGoesToTheDeadLetterTopic() throws Exception {
        String account = "acct-" + UUID.randomUUID();
        String order = UUID.randomUUID().toString();
        grants.grant(account, CAMPAIGN, 500, order); // the order id is already used for 500 credits...
        String conflicting = paymentConfirmed(order, account, CAMPAIGN, 999); // ...so a different amount is a contract violation
        String zero = paymentConfirmed(UUID.randomUUID().toString(), account, CAMPAIGN, 0);
        String marker = UUID.randomUUID().toString();
        for (String v : List.of(conflicting, zero, paymentConfirmed(marker, account, otherCampaign(), 5))) {
            kafka.send(new ProducerRecord<>(PAYMENT_TOPIC, CAMPAIGN.toString(), v)).get();
        }
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline && jdbc.sql("SELECT count(*) FROM credit_ledger_entry WHERE reference = :r")
                .param("r", "payment:" + marker).query(Integer.class).single() == 0) {
            Thread.sleep(200);
        }
        assertThat(queries.account(account, C).orElseThrow().available()).isEqualTo(500); // nothing was applied

        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KafkaFixture.brokers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "dlq-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (var consumer = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(PAYMENT_TOPIC + ".dlq"));
            List<String> dead = new ArrayList<>();
            long until = System.currentTimeMillis() + 20_000;
            while (dead.size() < 2 && System.currentTimeMillis() < until) {
                consumer.poll(Duration.ofMillis(500)).forEach(rec -> dead.add(rec.value()));
            }
            assertThat(dead).containsExactlyInAnyOrder(conflicting, zero);
        }
    }

    /** The HTTP contract (fields, status codes, error codes) Voting Core and clients rely on. */
    @Test
    void httpContractIsStable() throws Exception {
        String a = "acct-" + UUID.randomUUID();
        // credit is only created by payment events; there is no public grant endpoint any more
        assertThat(call("POST", "/v1/accounts/" + a + "/campaigns/" + C + "/grants", "{\"amount\":250,\"payment_reference\":\"p-" + a + "\"}").status())
                .isGreaterThanOrEqualTo(400);
        assertThat(call("GET", "/v1/accounts/" + a + "/campaigns/" + C, null).status()).isEqualTo(404);
        grants.grant(a, CAMPAIGN, 250, "p-" + a);
        Response granted = call("GET", "/v1/accounts/" + a + "/campaigns/" + C, null);
        assertThat(granted.status()).isEqualTo(200);
        assertThat(granted.body().get("account_id").asString()).isEqualTo(a);
        assertThat(granted.body().get("campaign_id").asString()).isEqualTo(C);
        assertThat(granted.body().get("available").asLong()).isEqualTo(250);
        assertThat(granted.body().get("reserved").asLong()).isZero();

        UUID key = UUID.randomUUID();
        String body = "{\"reservation_key\":\"" + key + "\",\"account_id\":\"" + a + "\",\"campaign_id\":\"" + C + "\",\"amount\":200,\"ttl_seconds\":0}";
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
                "{\"reservation_key\":\"" + UUID.randomUUID() + "\",\"account_id\":\"" + a + "\",\"campaign_id\":\"" + C + "\",\"amount\":100,\"ttl_seconds\":0}");
        assertThat(insufficient.status()).isEqualTo(409);
        assertThat(insufficient.body().at("/error/code").asString()).isEqualTo("INSUFFICIENT_CREDIT");

        Response tooLong = call("POST", "/internal/v1/reservations",
                "{\"reservation_key\":\"" + UUID.randomUUID() + "\",\"account_id\":\"" + "x".repeat(129) + "\",\"campaign_id\":\"" + C + "\",\"amount\":1,\"ttl_seconds\":0}");
        assertThat(tooLong.status()).isEqualTo(400);
        assertThat(tooLong.body().at("/error/code").asString()).isEqualTo("INVALID_REQUEST");

        Response ledger = call("GET", "/v1/accounts/" + a + "/campaigns/" + C + "/ledger", null);
        assertThat(ledger.body().valueStream().map(e -> e.get("entry_type").asString()).toList())
                .containsExactly("GRANT", "RESERVE");
        assertThat(ledger.body().get(1).get("reference").asString()).isEqualTo(created.body().get("reservation_id").asString());

        Response refund = call("POST", "/internal/v1/refunds", "{\"order_id\":\"p-" + a + "\"}");
        assertThat(refund.status()).isEqualTo(200);
        assertThat(refund.body().get("order_id").asString()).isEqualTo("p-" + a);
        assertThat(refund.body().get("campaign_id").asString()).isEqualTo(C);
        assertThat(refund.body().get("granted").asLong()).isEqualTo(250);
        assertThat(refund.body().get("refunded").asLong()).isEqualTo(50); // 250 granted, 200 reserved
        assertThat(refund.body().get("created").asBoolean()).isTrue();
        assertThat(call("POST", "/internal/v1/refunds", "{\"order_id\":\"p-" + a + "\"}").body().get("created").asBoolean()).isFalse();
        Response noGrant = call("POST", "/internal/v1/refunds", "{\"order_id\":\"missing-" + a + "\"}");
        assertThat(noGrant.status()).isEqualTo(404);
        assertThat(noGrant.body().at("/error/code").asString()).isEqualTo("GRANT_NOT_FOUND");

        assertThat(call("GET", "/internal/v1/reservations/" + UUID.randomUUID(), null).status()).isEqualTo(404);
        assertThat(call("GET", "/v1/accounts/acct-missing-" + UUID.randomUUID() + "/campaigns/" + C, null).status()).isEqualTo(404);
        assertThat(call("GET", "/v1/accounts/" + "x".repeat(129) + "/campaigns/" + C, null).status()).isEqualTo(404);
        assertThat(call("GET", "/v1/accounts/" + a + "/campaigns/not-a-uuid", null).status()).isEqualTo(404);
        // the same account has no balance in another campaign
        assertThat(call("GET", "/v1/accounts/" + a + "/campaigns/" + UUID.randomUUID(), null).status()).isEqualTo(404);
        Response noCampaign = call("POST", "/internal/v1/reservations",
                "{\"reservation_key\":\"" + UUID.randomUUID() + "\",\"account_id\":\"" + a + "\",\"amount\":1,\"ttl_seconds\":0}");
        assertThat(noCampaign.status()).isEqualTo(400);
    }
}
