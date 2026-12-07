package io.votee.campaign.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.votee.platform.outbox.OutboxCleanup;
import io.votee.platform.outbox.OutboxRelay;
import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CampaignServiceIntegrationTest {
    static final io.votee.platform.testing.TestTokens TOKENS = new io.votee.platform.testing.TestTokens();
    static final String CAMPAIGN_TOPIC = KafkaFixture.topic("campaign-events");
    static final String TALLY_TOPIC = KafkaFixture.topic("tally-events");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("votee.internal.token", () -> io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        r.add("spring.datasource.url", () -> DatabaseFixture.create("campaign_test") + "?currentSchema=campaign");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("spring.kafka.bootstrap-servers", KafkaFixture::brokers);
        r.add("votee.campaign.campaign-events-topic", () -> CAMPAIGN_TOPIC);
        r.add("votee.campaign.tally-events-topic", () -> TALLY_TOPIC);
        r.add("votee.campaign.finalization-grace", () -> "6s");
        r.add("votee.campaign.scheduler-enabled", () -> "false");
        r.add("votee.outbox.relay-enabled", () -> "false");
        r.add("votee.auth.jwks", TOKENS::jwks);
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired CampaignCommandService service;
    @Autowired OutboxRelay relay;
    @Autowired OutboxCleanup cleanup;
    @Autowired JdbcClient jdbc;
    @Autowired KafkaTemplate<String, String> kafka;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void outboxCleanupDeletesOnlyRowsPublishedBeforeTheRetention() {
        String aggregate = UUID.randomUUID().toString();
        java.util.function.Function<String, UUID> insert = published -> {
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id, partition_key, payload, occurred_at, published_at)"
                            + " VALUES (:id, 'test.Cleanup', 1, 'test', :agg, :agg, '{}'::jsonb, now(), " + published + ")")
                    .param("id", id).param("agg", aggregate).update();
            return id;
        };
        UUID old = insert.apply("now() - interval '8 days'");
        UUID recent = insert.apply("now() - interval '1 day'");
        UUID pending = insert.apply("NULL");

        try {
            assertThat(cleanup.run()).isGreaterThanOrEqualTo(1);

            java.util.function.Function<UUID, Long> rows = id -> jdbc.sql("SELECT count(*) FROM outbox_event WHERE event_id = :id")
                    .param("id", id).query(Long.class).single();
            assertThat(rows.apply(old)).as("published before the retention").isZero();
            assertThat(rows.apply(recent)).as("published inside the retention").isOne();
            assertThat(rows.apply(pending)).as("never published").isOne();
        } finally {
            // The unpublished row has no topic; leaving it would make the relay of another test fail.
            jdbc.sql("DELETE FROM outbox_event WHERE aggregate_id = :agg").param("agg", aggregate).update();
        }
    }

    @Test
    void apiDocsDocumentAdminOperationsAndOmitInternalOnes() throws Exception {
        var res = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode paths = new ObjectMapper().readTree(res.body()).path("paths");
        assertThat(paths.propertyNames()).noneMatch(p -> p.startsWith("/internal/"));
        assertThat(paths.path("/v1/campaigns").path("post").path("security").get(0).has("bearerAuth")).isTrue();
        assertThat(paths.path("/v1/campaigns").path("post").path("parameters").findValuesAsString("name"))
                .as("the verified Caller is not a request parameter").doesNotContain("caller");
    }


    @org.junit.jupiter.api.Test
    void internalEndpointsAreClosedWithoutTheServiceToken() throws Exception {
        for (String token : new String[] {null, "wrong"}) {
            var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/v1/campaigns/00000000-0000-0000-0000-000000000000/packages")).method("GET", HttpRequest.BodyPublishers.noBody());
            if (token != null) req.header("X-Votee-Internal-Token", token);
            HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isEqualTo(401);
            assertThat(res.body()).contains("INTERNAL_TOKEN_REQUIRED");
        }
    }

    record Response(int status, JsonNode body) {}

    Response call(String method, String path, Object body) throws Exception {
        return call(method, path, body, TOKENS.admin("admin-1"));
    }

    Response call(String method, String path, Object body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (path.startsWith("/internal/")) builder.header("X-Votee-Internal-Token", io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        HttpResponse<String> res = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()));
    }

    Object createRequest(Instant startsAt, Instant endsAt) {
        return mapper.readTree("""
                {"name":"Song of the year %s","starts_at":"%s","ends_at":"%s","timezone":"Asia/Ho_Chi_Minh",
                 "rules":{"free_votes_per_period":10,"quota_period":"DAY","max_votes_per_request":5,"free_vote_points":1,
                          "paid_vote_price":100,"paid_vote_points":10,"paid_votes_per_period":50},
                 "candidates":["Alpha","Beta"]}
                """.formatted(UUID.randomUUID(), startsAt, endsAt));
    }

    UUID createScheduled(Instant startsAt, Instant endsAt) throws Exception {
        Response created = call("POST", "/v1/campaigns", createRequest(startsAt, endsAt));
        assertThat(created.status()).isEqualTo(201);
        UUID id = UUID.fromString(created.body().get("campaign_id").asString());
        assertThat(call("POST", "/v1/campaigns/" + id + "/schedule", null).status()).isEqualTo(200);
        return id;
    }

    @Test
    void publicPagesNeedNoTokenListNewestFirstAndHideDrafts() throws Exception {
        Instant base = Instant.now().plusSeconds(4000L * 86400); // far ahead: these sort before every other campaign
        UUID first = createScheduled(base, base.plusSeconds(3600));
        UUID second = createScheduled(base.plusSeconds(86400), base.plusSeconds(86400 + 3600));
        UUID third = createScheduled(base.plusSeconds(2 * 86400), base.plusSeconds(2 * 86400 + 3600));
        Response draft = call("POST", "/v1/campaigns", createRequest(base.plusSeconds(3 * 86400), base.plusSeconds(3 * 86400 + 3600)));
        UUID draftId = UUID.fromString(draft.body().get("campaign_id").asString());

        // no token, newest start first, the draft is not listed
        Response page1 = call("GET", "/v1/public/campaigns?limit=2", null, null);
        assertThat(page1.status()).isEqualTo(200);
        assertThat(page1.body().get("campaigns").get(0).get("campaign_id").asString()).isEqualTo(third.toString());
        assertThat(page1.body().get("campaigns").get(1).get("campaign_id").asString()).isEqualTo(second.toString());
        var summary = page1.body().get("campaigns").get(0);
        assertThat(summary.get("status").asString()).isEqualTo("SCHEDULED");
        assertThat(summary.get("candidate_count").asInt()).isEqualTo(2);
        assertThat(summary.get("paid_voting").asBoolean()).isTrue();
        assertThat(summary.get("min_identity").asString()).isEqualTo("ACCOUNT");

        // the cursor continues exactly where the page ended
        String cursor = page1.body().get("next_cursor").asString();
        Response page2 = call("GET", "/v1/public/campaigns?limit=2&cursor=" + cursor, null, null);
        assertThat(page2.status()).isEqualTo(200);
        assertThat(page2.body().get("campaigns").get(0).get("campaign_id").asString()).isEqualTo(first.toString());
        Response all = call("GET", "/v1/public/campaigns?limit=200", null, null);
        assertThat(all.body().get("campaigns").valueStream().map(c -> c.get("campaign_id").asString())).doesNotContain(draftId.toString());

        // detail: what a voter needs, nothing an administrator needs
        Response detail = call("GET", "/v1/public/campaigns/" + first, null, null);
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.body().get("rules").get("paid_vote_price").asInt()).isEqualTo(100);
        assertThat(detail.body().get("candidates")).hasSize(2);
        assertThat(detail.body().propertyNames()).doesNotContain("snapshot_version", "rule_set_version", "final_tally_checksum", "updated_at");
        assertThat(call("GET", "/v1/public/campaigns/" + draftId, null, null).status()).isEqualTo(404);
        assertThat(call("GET", "/v1/public/campaigns/" + UUID.randomUUID(), null, null).status()).isEqualTo(404);

        // filters and bad input
        var scheduled = call("GET", "/v1/public/campaigns?status=SCHEDULED&limit=200", null, null).body().get("campaigns");
        assertThat(scheduled.valueStream().map(c -> c.get("status").asString())).containsOnly("SCHEDULED");
        assertThat(scheduled.valueStream().map(c -> c.get("campaign_id").asString())).contains(first.toString(), second.toString(), third.toString());
        assertThat(call("GET", "/v1/public/campaigns?status=FINALIZED&status=FINALIZING&limit=200", null, null).body().get("campaigns")
                .valueStream().map(c -> c.get("campaign_id").asString())).doesNotContain(first.toString());
        for (String bad : new String[] {"limit=0", "limit=201", "status=DRAFT", "status=NOPE", "cursor=***", "cursor=bm90LWpzb24"}) {
            assertThat(call("GET", "/v1/public/campaigns?" + bad, null, null).status()).as(bad).isEqualTo(400);
        }
        // administrator endpoints stay closed
        assertThat(call("GET", "/v1/campaigns/" + first, null, null).status()).isEqualTo(401);
        assertThat(call("GET", "/v1/campaigns/" + first, null, TOKENS.account("someone")).status()).isEqualTo(403);
    }

    @Test
    void lifecycleOverHttpWithAuditAndOutbox() throws Exception {
        Instant now = Instant.now();
        UUID id = createScheduled(now.minusSeconds(1), now.plusSeconds(3600));

        service.advanceDueCampaigns();
        assertThat(call("GET", "/v1/campaigns/" + id, null).body().get("status").asString()).isEqualTo("ACTIVE");
        assertThat(call("POST", "/v1/campaigns/" + id + "/pause", null).status()).isEqualTo(200);

        Response invalid = call("POST", "/v1/campaigns/" + id + "/pause", null);
        assertThat(invalid.status()).isEqualTo(409);
        assertThat(invalid.body().at("/error/code").asString()).isEqualTo("INVALID_STATE");

        Response bad = call("PUT", "/v1/campaigns/" + id + "/window",
                mapper.readTree("{\"starts_at\":\"%s\",\"ends_at\":\"%s\"}".formatted(now.minusSeconds(1), now.plusSeconds(10))));
        assertThat(bad.status()).isEqualTo(409); // shortening is not allowed once started

        List<String> statuses = call("GET", "/v1/campaigns/" + id + "/transitions", null).body().valueStream()
                .map(t -> t.get("to_status").asString()).toList();
        assertThat(statuses).containsExactly("DRAFT", "SCHEDULED", "ACTIVE", "PAUSED");

        List<Long> versions = jdbc.sql("""
                SELECT (payload->>'snapshot_version')::bigint FROM outbox_event
                 WHERE aggregate_id = :id AND event_type = 'campaign.CampaignSnapshotPublished' ORDER BY id
                """).param("id", id.toString()).query(Long.class).list();
        assertThat(versions).hasSize(4).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void adminApiRequiresAnAdminToken() throws Exception {
        Instant now = Instant.now();
        Object body = createRequest(now.plusSeconds(60), now.plusSeconds(3600));
        Response none = call("POST", "/v1/campaigns", body, null);
        assertThat(none.status()).isEqualTo(401);
        assertThat(none.body().at("/error/code").asString()).isEqualTo("UNAUTHENTICATED");
        assertThat(call("POST", "/v1/campaigns", body, "garbage").status()).isEqualTo(401);
        Response account = call("POST", "/v1/campaigns", body, TOKENS.account("user-1"));
        assertThat(account.status()).isEqualTo(403);
        assertThat(account.body().at("/error/code").asString()).isEqualTo("ADMIN_REQUIRED");
        String legacyGuest = TOKENS.token("g_x", "GUEST", "GUEST", List.of(), Instant.now().plusSeconds(600));
        assertThat(call("POST", "/v1/campaigns", body, legacyGuest).status()).isEqualTo(401);

        // the audit trail records the verified subject, not a client-chosen header
        Response created = call("POST", "/v1/campaigns", body, TOKENS.admin("admin-42"));
        assertThat(created.status()).isEqualTo(201);
        UUID id = UUID.fromString(created.body().get("campaign_id").asString());
        assertThat(call("GET", "/v1/campaigns/" + id + "/transitions", null).body().get(0).get("actor").asString()).isEqualTo("admin-42");
    }

    @Test
    void auditorsReadButChangeNothing() throws Exception {
        Instant now = Instant.now();
        UUID id = UUID.fromString(call("POST", "/v1/campaigns", createRequest(now.plusSeconds(60), now.plusSeconds(3600)))
                .body().get("campaign_id").asString());
        String auditor = TOKENS.auditor("auditor-1");
        assertThat(call("GET", "/v1/campaigns/" + id, null, auditor).status()).isEqualTo(200);
        assertThat(call("GET", "/v1/campaigns/" + id + "/transitions", null, auditor).status()).isEqualTo(200);
        Response change = call("POST", "/v1/campaigns/" + id + "/schedule", null, auditor);
        assertThat(change.status()).isEqualTo(403);
        assertThat(change.body().at("/error/code").asString()).isEqualTo("ADMIN_REQUIRED");
    }

    @Test
    void accountAgeAndRankingFreezeAreRulesLikeTheOthers() throws Exception {
        Instant now = Instant.now();
        Response created = call("POST", "/v1/campaigns", mapper.readTree("""
                {"name":"Age %s","starts_at":"%s","ends_at":"%s","timezone":"Asia/Ho_Chi_Minh",
                 "rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,"paid_vote_price":0,"paid_vote_points":0,
                          "min_identity":"ACCOUNT","min_account_age_seconds":86400,"ranking_freeze_seconds":600,"otp_max_age_seconds":300},
                 "candidates":["A","B"]}
                """.formatted(UUID.randomUUID(), now.plusSeconds(60), now.plusSeconds(3600))));
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().at("/rules/min_account_age_seconds").asInt()).isEqualTo(86400);
        assertThat(created.body().at("/rules/ranking_freeze_seconds").asInt()).isEqualTo(600);
        assertThat(created.body().at("/rules/otp_max_age_seconds").asInt()).isEqualTo(300);

        Response defaultAge = call("POST", "/v1/campaigns", mapper.readTree("""
                {"name":"AgeDefault %s","starts_at":"%s","ends_at":"%s","timezone":"Asia/Ho_Chi_Minh",
                 "rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,"paid_vote_price":0,"paid_vote_points":0,
                          "min_account_age_seconds":60},
                 "candidates":["A"]}
                """.formatted(UUID.randomUUID(), now.plusSeconds(60), now.plusSeconds(3600))));
        assertThat(defaultAge.status()).as("default policy is ACCOUNT so account age is valid").isEqualTo(201);
        assertThat(defaultAge.body().at("/rules/min_identity").asString()).isEqualTo("ACCOUNT");
        assertThat(defaultAge.body().at("/rules/min_account_age_seconds").asInt()).isEqualTo(60);

        Response tooLong = call("POST", "/v1/campaigns", mapper.readTree("""
                {"name":"Freeze %s","starts_at":"%s","ends_at":"%s","timezone":"Asia/Ho_Chi_Minh",
                 "rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,"paid_vote_price":0,"paid_vote_points":0,
                          "ranking_freeze_seconds":2592001},
                 "candidates":["A"]}
                """.formatted(UUID.randomUUID(), now.plusSeconds(60), now.plusSeconds(3600))));
        assertThat(tooLong.status()).isEqualTo(400);
    }

    @Test
    void accessPolicyDefaultsToAccountAndRejectsGuest() throws Exception {
        Instant now = Instant.now();
        // paid rules without min_identity default to ACCOUNT
        Response paid = call("POST", "/v1/campaigns", createRequest(now.plusSeconds(60), now.plusSeconds(3600)));
        assertThat(paid.status()).isEqualTo(201);
        assertThat(paid.body().at("/rules/min_identity").asString()).isEqualTo("ACCOUNT");
        UUID id = UUID.fromString(paid.body().get("campaign_id").asString());

        // free-only rules also default to ACCOUNT
        Object free = mapper.readTree("""
                {"name":"Free %s","starts_at":"%s","ends_at":"%s","timezone":"Asia/Ho_Chi_Minh",
                 "rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,
                          "paid_vote_price":0,"paid_vote_points":0},
                 "candidates":["A"]}
                """.formatted(UUID.randomUUID(), now.plusSeconds(60), now.plusSeconds(3600)));
        Response freeCreated = call("POST", "/v1/campaigns", free);
        assertThat(freeCreated.status()).as(String.valueOf(freeCreated.body())).isEqualTo(201);
        assertThat(freeCreated.body().at("/rules/min_identity").asString()).isEqualTo("ACCOUNT");

        // GUEST is rejected at creation (both free and paid) and when rules change
        Object guestFree = mapper.readTree("""
                {"name":"BadFree %s","starts_at":"%s","ends_at":"%s","timezone":"Asia/Ho_Chi_Minh",
                 "rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,
                          "paid_vote_price":0,"paid_vote_points":0,"min_identity":"GUEST"},
                 "candidates":["A"]}
                """.formatted(UUID.randomUUID(), now.plusSeconds(60), now.plusSeconds(3600)));
        assertThat(call("POST", "/v1/campaigns", guestFree).status()).isEqualTo(400);

        Object guestPaid = mapper.readTree("""
                {"name":"BadPaid %s","starts_at":"%s","ends_at":"%s","timezone":"Asia/Ho_Chi_Minh",
                 "rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,
                          "paid_vote_price":10,"paid_vote_points":2,"min_identity":"GUEST"},
                 "candidates":["A"]}
                """.formatted(UUID.randomUUID(), now.plusSeconds(60), now.plusSeconds(3600)));
        assertThat(call("POST", "/v1/campaigns", guestPaid).status()).isEqualTo(400);

        Response viaRules = call("PUT", "/v1/campaigns/" + id + "/rules", mapper.readTree("""
                {"rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,
                          "paid_vote_price":10,"paid_vote_points":2,"min_identity":"GUEST"}}"""));
        assertThat(viaRules.status()).isEqualTo(400);

        Response verified = call("PUT", "/v1/campaigns/" + id + "/rules", mapper.readTree("""
                {"rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,
                          "paid_vote_price":10,"paid_vote_points":2,"min_identity":"VERIFIED_ACCOUNT"}}"""));
        assertThat(verified.status()).isEqualTo(200);
        assertThat(verified.body().at("/rules/min_identity").asString()).isEqualTo("VERIFIED_ACCOUNT");
        // the snapshot sent to Voting Core carries the policy
        String published = jdbc.sql("SELECT payload->'rules'->>'min_identity' FROM outbox_event WHERE aggregate_id = :id ORDER BY id DESC LIMIT 1")
                .param("id", id.toString()).query(String.class).single();
        assertThat(published).isEqualTo("VERIFIED_ACCOUNT");
    }

    @Test
    void votePackagesAreCampaignConfigurationReadByPayment() throws Exception {
        Instant now = Instant.now();
        UUID id = UUID.fromString(call("POST", "/v1/campaigns", createRequest(now.plusSeconds(60), now.plusSeconds(3600)))
                .body().get("campaign_id").asString());
        String base = "/v1/campaigns/" + id + "/packages";

        Response created = call("POST", base, mapper.readTree("{\"name\":\"Starter\",\"price\":99000,\"currency\":\"VND\",\"credits\":1000}"));
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().get("active").asBoolean()).isTrue();
        String packageId = created.body().get("package_id").asString();

        // payment-service reads the package, with the campaign status, over the internal API
        Response entry = call("GET", "/internal/v1/campaigns/" + id + "/packages/" + packageId, null, null);
        assertThat(entry.status()).isEqualTo(200);
        assertThat(entry.body().get("price").asLong()).isEqualTo(99000);
        assertThat(entry.body().get("credits").asLong()).isEqualTo(1000);
        assertThat(entry.body().get("campaign_status").asString()).isEqualTo("DRAFT");

        Response updated = call("PUT", base + "/" + packageId, mapper.readTree("{\"name\":\"Starter\",\"price\":149000,\"currency\":\"VND\",\"credits\":1000,\"active\":false}"));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(call("GET", "/internal/v1/campaigns/" + id + "/packages/" + packageId, null, null).body().get("price").asLong()).isEqualTo(149000);
        assertThat(call("GET", base, null).body()).hasSize(1);

        assertThat(call("POST", base, mapper.readTree("{\"name\":\"Bad\",\"price\":0,\"currency\":\"VND\",\"credits\":10}")).status()).isEqualTo(400);
        assertThat(call("POST", base, mapper.readTree("{\"name\":\"Bad\",\"price\":10,\"currency\":\"vnd\",\"credits\":10}")).status()).isEqualTo(400);
        assertThat(call("GET", "/internal/v1/campaigns/" + id + "/packages/" + UUID.randomUUID(), null, null).status()).isEqualTo(404);
        assertThat(call("GET", "/internal/v1/campaigns/" + UUID.randomUUID() + "/packages", null, null).status()).isEqualTo(404);

        // the admin endpoints need the ADMIN role; a campaign without paid votes sells nothing
        assertThat(call("POST", base, mapper.readTree("{\"name\":\"X\",\"price\":1,\"currency\":\"VND\",\"credits\":1}"), TOKENS.account("u")).status()).isEqualTo(403);
        Object free = mapper.readTree("""
                {"name":"Free %s","starts_at":"%s","ends_at":"%s","timezone":"UTC",
                 "rules":{"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,
                          "paid_vote_price":0,"paid_vote_points":0},"candidates":["A"]}
                """.formatted(UUID.randomUUID(), now.plusSeconds(60), now.plusSeconds(3600)));
        String freeId = call("POST", "/v1/campaigns", free).body().get("campaign_id").asString();
        Response notPaid = call("POST", "/v1/campaigns/" + freeId + "/packages", mapper.readTree("{\"name\":\"X\",\"price\":1,\"currency\":\"VND\",\"credits\":1}"));
        assertThat(notPaid.status()).isEqualTo(400);
        assertThat(notPaid.body().at("/error/message").asString()).contains("paid voting is not enabled");
    }

    @Test
    void validationErrorsUseTheSharedFormat() throws Exception {
        Instant now = Instant.now();
        Response r = call("POST", "/v1/campaigns", createRequest(now.plusSeconds(10), now.plusSeconds(5)));
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body().at("/error/code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(call("GET", "/v1/campaigns/" + UUID.randomUUID(), null).status()).isEqualTo(404);
    }

    @Test
    void relayPublishesSnapshotsMatchingTheVotingCoreContract() throws Exception {
        Instant now = Instant.now();
        UUID id = createScheduled(now.plusSeconds(60), now.plusSeconds(3600));
        while (relay.publishBatch() > 0) {
            // drain
        }

        List<JsonNode> events = new ArrayList<>();
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KafkaFixture.brokers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (var consumer = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(CAMPAIGN_TOPIC));
            long deadline = System.currentTimeMillis() + 20_000;
            while (events.size() < 2 && System.currentTimeMillis() < deadline) {
                for (var rec : consumer.poll(Duration.ofMillis(500))) {
                    JsonNode env = mapper.readTree(rec.value());
                    if (env.at("/payload/campaign_id").asString().equals(id.toString())) {
                        assertThat(rec.key()).isEqualTo(id.toString());
                        events.add(env);
                    }
                }
            }
        }
        assertThat(events).hasSize(2);
        JsonNode last = events.get(1);
        assertThat(last.get("event_type").asString()).isEqualTo("campaign.CampaignSnapshotPublished");
        assertThat(last.get("schema_version").asInt()).isEqualTo(1);
        JsonNode payload = last.get("payload");
        assertThat(payload.get("status").asString()).isEqualTo("SCHEDULED");
        assertThat(payload.get("snapshot_version").asLong()).isEqualTo(2);
        assertThat(payload.at("/rules/free_votes_per_period").asInt()).isEqualTo(10);
        assertThat(payload.at("/rules/paid_vote_price").asInt()).isEqualTo(100);
        assertThat(payload.at("/candidates/0/status").asString()).isEqualTo("ACTIVE");
        assertThat(Instant.parse(payload.get("ends_at").asString())).isNotNull();
    }

    @Test
    void finalizationWaitsForTheClosingBarrierThenRecordsTheTally() throws Exception {
        Instant now = Instant.now();
        UUID id = createScheduled(now.minusSeconds(1), now.plusSeconds(3600));
        service.advanceDueCampaigns();
        assertThat(call("POST", "/v1/campaigns/" + id + "/end", mapper.readTree("{\"reason\":\"test\"}")).status()).isEqualTo(200);

        service.advanceDueCampaigns();
        assertThat(status(id)).isEqualTo("ENDED"); // grace not yet passed
        Thread.sleep(6_500);
        service.advanceDueCampaigns();
        assertThat(status(id)).isEqualTo("FINALIZING");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE aggregate_id = :id AND event_type = 'campaign.FinalizationRequested'")
                .param("id", id.toString()).query(Long.class).single()).isEqualTo(1);

        String tally = """
                {"event_id":"%s","event_type":"voting.FinalTallyComputed","schema_version":1,"aggregate_id":"%s",
                 "occurred_at":"%s","payload":{"campaign_id":"%s","tally_version":1,"checksum":"abc123"}}
                """.formatted(UUID.randomUUID(), id, Instant.now(), id);
        kafka.send(new ProducerRecord<>(TALLY_TOPIC, id.toString(), tally)).get();
        kafka.send(new ProducerRecord<>(TALLY_TOPIC, id.toString(), tally)).get(); // duplicate delivery
        kafka.send(new ProducerRecord<>(TALLY_TOPIC, id.toString(), "not json")).get(); // poison

        long deadline = System.currentTimeMillis() + 30_000;
        while (!status(id).equals("FINALIZED") && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
        }
        JsonNode c = call("GET", "/v1/campaigns/" + id, null).body();
        assertThat(c.get("status").asString()).isEqualTo("FINALIZED");
        assertThat(c.get("final_tally_checksum").asString()).isEqualTo("abc123");

        // Without a review period the scheduler leaves FINALIZED alone; with one that has passed it certifies.
        service.advanceDueCampaigns();
        assertThat(status(id)).isEqualTo("FINALIZED");
        jdbc.sql("UPDATE campaign SET review_period_seconds = 1, finalized_at = now() - interval '2 seconds' WHERE campaign_id = :id")
                .param("id", id).update();
        service.advanceDueCampaigns();
        assertThat(status(id)).isEqualTo("FINALIZED"); // the review period passed, the integrity review has not cleared it
        String cleared = """
                {"event_id":"%s","event_type":"voting.ReviewCleared","schema_version":1,"aggregate_id":"%s",
                 "occurred_at":"%s","payload":{"campaign_id":"%s","tally_version":1,"cleared_at":"%s"}}
                """.formatted(UUID.randomUUID(), id, Instant.now(), id, Instant.now());
        kafka.send(new ProducerRecord<>(TALLY_TOPIC, id.toString(), cleared)).get();
        deadline = System.currentTimeMillis() + 30_000;
        while (!status(id).equals("CERTIFIED") && System.currentTimeMillis() < deadline) {
            service.advanceDueCampaigns();
            Thread.sleep(200);
        }
        assertThat(status(id)).isEqualTo("CERTIFIED");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_event WHERE aggregate_id = :id AND event_type = 'campaign.CampaignSnapshotPublished'
                   AND payload ->> 'status' = 'CERTIFIED'
                """).param("id", id.toString()).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void concurrentCommandsChangeStateOnce() throws Exception {
        Instant now = Instant.now();
        UUID id = createScheduled(now.minusSeconds(1), now.plusSeconds(3600));
        service.advanceDueCampaigns();

        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                calls.add(() -> call("POST", "/v1/campaigns/" + id + "/pause", null).status());
            }
            List<Integer> codes = new ArrayList<>();
            for (var f : pool.invokeAll(calls)) codes.add(f.get());
            assertThat(codes).filteredOn(c -> c == 200).hasSize(1);
            assertThat(codes).filteredOn(c -> c == 409).hasSize(7);
        }
        long pauses = jdbc.sql("SELECT count(*) FROM campaign_transition WHERE campaign_id = :id AND to_status = 'PAUSED'")
                .param("id", id).query(Long.class).single();
        assertThat(pauses).isEqualTo(1);
    }

    String status(UUID id) throws Exception {
        return call("GET", "/v1/campaigns/" + id, null).body().get("status").asString();
    }
}
