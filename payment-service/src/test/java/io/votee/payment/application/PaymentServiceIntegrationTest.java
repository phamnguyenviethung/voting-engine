package io.votee.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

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

import io.votee.payment.application.port.CreditRefunds;
import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.domain.exception.GrantPendingException;
import io.votee.payment.domain.model.PackageOffer;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.infrastructure.provider.FakePaymentProvider;
import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import io.votee.platform.testing.TestTokens;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PaymentServiceIntegrationTest {
    static final TestTokens TOKENS = new TestTokens();
    static final UUID CAMPAIGN = UUID.randomUUID();
    static final UUID PACKAGE = UUID.randomUUID();
    static final Map<UUID, PackageOffer> OFFERS = new ConcurrentHashMap<>();
    static volatile Optional<CreditRefunds.Result> refundResult = Optional.of(new CreditRefunds.Result(1000, 400));
    /** Runs while the fake credit-service is answering a refund, as another request would. */
    static volatile Runnable duringRefund;

    /** campaign-service and credit-service are replaced by fakes; the real HTTP adapters have their own contract test. */
    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        PackageCatalog catalog() {
            return new PackageCatalog() {
                @Override
                public Optional<PackageOffer> find(UUID campaignId, UUID packageId) {
                    return Optional.ofNullable(OFFERS.get(packageId)).filter(o -> o.campaignId().equals(campaignId));
                }

                @Override
                public List<PackageOffer> listActive(UUID campaignId) {
                    return OFFERS.values().stream().filter(o -> o.campaignId().equals(campaignId) && o.active()).toList();
                }
            };
        }

        @Bean
        @Primary
        CreditRefunds credit() {
            return orderId -> {
                Runnable hook = duringRefund;
                if (hook != null) hook.run();
                return refundResult.orElseThrow(() -> new GrantPendingException("not yet"));
            };
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("votee.internal.token", () -> io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        r.add("spring.datasource.url", () -> DatabaseFixture.create("payment_test") + "?currentSchema=payment");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("spring.kafka.bootstrap-servers", KafkaFixture::brokers);
        r.add("votee.payment.payment-events-topic", () -> KafkaFixture.topic("payment-events"));
        r.add("votee.outbox.relay-enabled", () -> "false");
        r.add("votee.payment.fake-provider-secret", () -> "test-fake-secret");
        r.add("votee.payment.fake-provider-enabled", () -> "true");
        r.add("votee.payment.reconciliation-enabled", () -> "false");
        r.add("votee.payment.pending-after", () -> "0s");
        r.add("votee.auth.jwks", TOKENS::jwks);
    }

    @Autowired ObjectMapper mapper;
    @Autowired JdbcClient jdbc;
    @Autowired FakePaymentProvider provider;
    @Autowired ReconcileOrdersService reconciliation;
    @LocalServerPort int port;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void apiDocsDocumentBuyerOperationsAndOmitInternalOnes() throws Exception {
        var res = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode paths = new ObjectMapper().readTree(res.body()).path("paths");
        assertThat(paths.propertyNames()).noneMatch(p -> p.startsWith("/internal/"));
        assertThat(paths.path("/v1/webhooks/{provider}").path("post").has("security")).isFalse();
        assertThat(paths.path("/v1/orders").path("post").path("security").get(0).has("bearerAuth")).isTrue();
    }


    @org.junit.jupiter.api.Test
    void internalEndpointsAreClosedWithoutTheServiceToken() throws Exception {
        for (String token : new String[] {null, "wrong"}) {
            var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/v1/orders/00000000-0000-0000-0000-000000000000/refund")).method("POST", HttpRequest.BodyPublishers.noBody());
            if (token != null) req.header("X-Votee-Internal-Token", token);
            HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isEqualTo(401);
            assertThat(res.body()).contains("INTERNAL_TOKEN_REQUIRED");
        }
    }

    record Response(int status, JsonNode body) {
        String code() {
            return body.at("/error/code").asString();
        }
    }

    Response call(String method, String path, String json, String token, String... headers) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (token != null) req.header("Authorization", "Bearer " + token);
        for (int i = 0; i < headers.length; i += 2) req.header(headers[i], headers[i + 1]);
        if (path.startsWith("/internal/")) req.header("X-Votee-Internal-Token", io.votee.platform.testing.TestTokens.INTERNAL_TOKEN);
        HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()));
    }

    PackageOffer offer(UUID campaign, long price, long credits) {
        var o = new PackageOffer(UUID.randomUUID(), campaign, "Bundle", price, "VND", credits, true, true);
        OFFERS.put(o.packageId(), o);
        return o;
    }

    String buyer() {
        return "acc-" + UUID.randomUUID();
    }

    Response order(String account, UUID campaign, UUID pkg) throws Exception {
        return call("POST", "/v1/orders", "{\"campaign_id\":\"" + campaign + "\",\"package_id\":\"" + pkg + "\"}", TOKENS.account(account));
    }

    UUID newOrder(String account, PackageOffer o) throws Exception {
        Response r = order(account, o.campaignId(), o.packageId());
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return UUID.fromString(r.body().get("order_id").asString());
    }

    /** The provider's signed callback. */
    Response webhook(UUID orderId, ProviderEventType type, String eventId) throws Exception {
        String body = provider.simulate(orderId, type, eventId);
        return call("POST", "/v1/webhooks/fake", body, null, FakePaymentProvider.SIGNATURE_HEADER, provider.sign(body));
    }

    Response webhook(UUID orderId, ProviderEventType type) throws Exception {
        return webhook(orderId, type, UUID.randomUUID().toString());
    }

    List<JsonNode> confirmations(UUID orderId) {
        return jdbc.sql("SELECT payload::text FROM outbox_event WHERE event_type = 'payment.PaymentConfirmed' AND aggregate_id = :id ORDER BY id")
                .param("id", orderId.toString()).query(String.class).list().stream().map(mapper::readTree).toList();
    }

    String state(UUID orderId) {
        return jdbc.sql("SELECT state FROM payment_order WHERE order_id = :id").param("id", orderId).query(String.class).single();
    }

    @Test
    void aPaidOrderPublishesPaymentConfirmedWithTheSnapshot() throws Exception {
        PackageOffer o = offer(CAMPAIGN, 99_000, 1000);
        String account = buyer();
        Response created = order(account, CAMPAIGN, o.packageId());
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().get("state").asString()).isEqualTo("PENDING");
        assertThat(created.body().get("amount").asLong()).isEqualTo(99_000);
        assertThat(created.body().get("credits").asLong()).isEqualTo(1000);
        assertThat(created.body().get("checkout_url").asString()).startsWith("https://fake-pay.votee.local/checkout/");
        UUID id = UUID.fromString(created.body().get("order_id").asString());
        assertThat(confirmations(id)).isEmpty();

        assertThat(webhook(id, ProviderEventType.SUCCEEDED).body().get("status").asString()).isEqualTo("applied");
        assertThat(state(id)).isEqualTo("PAID");
        List<JsonNode> events = confirmations(id);
        assertThat(events).hasSize(1);
        JsonNode payload = events.getFirst();
        assertThat(payload.get("order_id").asString()).isEqualTo(id.toString());
        assertThat(payload.get("account_id").asString()).isEqualTo(account);
        assertThat(payload.get("campaign_id").asString()).isEqualTo(CAMPAIGN.toString());
        assertThat(payload.get("credits").asLong()).isEqualTo(1000);
        assertThat(payload.get("amount").asLong()).isEqualTo(99_000);
        assertThat(payload.get("currency").asString()).isEqualTo("VND");

        // only the owner sees the order
        assertThat(call("GET", "/v1/orders/" + id, null, TOKENS.account(account)).body().get("state").asString()).isEqualTo("PAID");
        assertThat(call("GET", "/v1/orders/" + id, null, TOKENS.account(buyer())).status()).isEqualTo(404);
    }

    @Test
    void aDuplicateWebhookGrantsOnce() throws Exception {
        PackageOffer o = offer(CAMPAIGN, 50_000, 500);
        UUID id = newOrder(buyer(), o);
        String eventId = "evt-" + UUID.randomUUID();

        List<String> statuses = new ArrayList<>();
        for (int i = 0; i < 4; i++) statuses.add(webhook(id, ProviderEventType.SUCCEEDED, eventId).body().get("status").asString());
        assertThat(statuses).containsExactly("applied", "duplicate", "duplicate", "duplicate");

        // the same success under a new event id (the provider re-sent it) changes nothing either
        assertThat(webhook(id, ProviderEventType.SUCCEEDED).body().get("status").asString()).isEqualTo("ignored");
        assertThat(confirmations(id)).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM webhook_event WHERE order_id = :id").param("id", id).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void concurrentDeliveriesOfOneEventGrantOnce() throws Exception {
        PackageOffer o = offer(CAMPAIGN, 50_000, 500);
        UUID id = newOrder(buyer(), o);
        String eventId = "evt-" + UUID.randomUUID();
        String body = provider.simulate(id, ProviderEventType.SUCCEEDED, eventId);
        String signature = provider.sign(body);

        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                tasks.add(() -> call("POST", "/v1/webhooks/fake", body, null, FakePaymentProvider.SIGNATURE_HEADER, signature)
                        .body().get("status").asString());
            }
            List<String> results = new ArrayList<>();
            for (var f : pool.invokeAll(tasks)) results.add(f.get());
            assertThat(results.stream().filter("applied"::equals)).hasSize(1);
            assertThat(results.stream().filter("duplicate"::equals)).hasSize(15);
        }
        assertThat(confirmations(id)).hasSize(1);
        assertThat(state(id)).isEqualTo("PAID");
    }

    @Test
    void outOfOrderEventsConverge() throws Exception {
        // failure, then success: the success repairs the stale failure
        UUID a = newOrder(buyer(), offer(CAMPAIGN, 10_000, 100));
        webhook(a, ProviderEventType.FAILED);
        assertThat(state(a)).isEqualTo("FAILED");
        webhook(a, ProviderEventType.SUCCEEDED);
        assertThat(state(a)).isEqualTo("PAID");
        assertThat(confirmations(a)).hasSize(1);

        // success, then a late failure: ignored
        UUID b = newOrder(buyer(), offer(CAMPAIGN, 10_000, 100));
        webhook(b, ProviderEventType.SUCCEEDED);
        webhook(b, ProviderEventType.FAILED);
        assertThat(state(b)).isEqualTo("PAID");

        // dispute before the success: confirm first, then the debt; the late success changes nothing
        String account = buyer();
        UUID c = newOrder(account, offer(CAMPAIGN, 10_000, 100));
        webhook(c, ProviderEventType.DISPUTED);
        assertThat(state(c)).isEqualTo("DISPUTED");
        webhook(c, ProviderEventType.SUCCEEDED);
        webhook(c, ProviderEventType.FAILED);
        assertThat(state(c)).isEqualTo("DISPUTED");
        assertThat(confirmations(c)).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM payment_debt WHERE order_id = :id").param("id", c).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aChargebackBlocksPurchasesInThatCampaignUntilTheDebtIsSettled() throws Exception {
        PackageOffer o = offer(CAMPAIGN, 20_000, 200);
        UUID otherCampaign = UUID.randomUUID();
        PackageOffer elsewhere = offer(otherCampaign, 20_000, 200);
        String account = buyer();
        UUID id = newOrder(account, o);
        webhook(id, ProviderEventType.SUCCEEDED);
        assertThat(confirmations(id)).hasSize(1);

        webhook(id, ProviderEventType.DISPUTED);
        assertThat(state(id)).isEqualTo("DISPUTED");
        // a repeated dispute (new event id) does not open a second debt
        webhook(id, ProviderEventType.DISPUTED);
        Response debts = call("GET", "/v1/accounts/me/debts", null, TOKENS.account(account));
        assertThat(debts.body()).hasSize(1);
        JsonNode debt = debts.body().get(0);
        assertThat(debt.get("state").asString()).isEqualTo("OPEN");
        assertThat(debt.get("amount").asLong()).isEqualTo(20_000);
        assertThat(debt.get("order_id").asString()).isEqualTo(id.toString());

        // accepted votes stand: a chargeback produces no event that undoes the grant, only the debt
        assertThat(confirmations(id)).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE aggregate_id = :id").param("id", id.toString()).query(Integer.class).single()).isEqualTo(1);

        Response blocked = order(account, CAMPAIGN, o.packageId());
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(blocked.code()).isEqualTo("PURCHASE_BLOCKED");
        assertThat(blocked.body().at("/error/debt_id").asString()).isEqualTo(debt.get("debt_id").asString());
        assertThat(blocked.body().at("/error/amount").asLong()).isEqualTo(20_000);
        // other campaigns and other accounts are not affected
        assertThat(order(account, otherCampaign, elsewhere.packageId()).status()).isEqualTo(201);
        assertThat(order(buyer(), CAMPAIGN, o.packageId()).status()).isEqualTo(201);

        // settling: a settlement order for the debt amount; asking again returns the same order
        UUID debtId = UUID.fromString(debt.get("debt_id").asString());
        Response settlement = call("POST", "/v1/debts/" + debtId + "/settlement", null, TOKENS.account(account));
        assertThat(settlement.status()).isEqualTo(201);
        assertThat(settlement.body().get("kind").asString()).isEqualTo("DEBT_SETTLEMENT");
        assertThat(settlement.body().get("amount").asLong()).isEqualTo(20_000);
        assertThat(settlement.body().get("credits").asLong()).isZero();
        UUID settlementId = UUID.fromString(settlement.body().get("order_id").asString());
        assertThat(call("POST", "/v1/debts/" + debtId + "/settlement", null, TOKENS.account(account)).body().get("order_id").asString())
                .isEqualTo(settlementId.toString());
        assertThat(order(account, CAMPAIGN, o.packageId()).status()).isEqualTo(409); // still blocked until it is paid

        webhook(settlementId, ProviderEventType.SUCCEEDED);
        assertThat(call("GET", "/v1/accounts/me/debts", null, TOKENS.account(account)).body().get(0).get("state").asString()).isEqualTo("SETTLED");
        assertThat(confirmations(settlementId)).isEmpty(); // paying off a debt grants no credit
        assertThat(order(account, CAMPAIGN, o.packageId()).status()).isEqualTo(201);

        // somebody else's debt cannot be settled by this account
        assertThat(call("POST", "/v1/debts/" + debtId + "/settlement", null, TOKENS.account(buyer())).status()).isEqualTo(404);
        assertThat(call("POST", "/v1/debts/" + debtId + "/settlement", null, TOKENS.account(account)).status()).isEqualTo(400); // already settled
    }

    @Test
    void theOrderKeepsThePriceItWasCreatedAt() throws Exception {
        PackageOffer o = offer(CAMPAIGN, 100_000, 1000);
        String account = buyer();
        UUID first = newOrder(account, o);

        OFFERS.put(o.packageId(), new PackageOffer(o.packageId(), CAMPAIGN, "Bundle", 500_000, "VND", 1000, true, true)); // price goes up
        UUID second = newOrder(account, o);
        webhook(first, ProviderEventType.SUCCEEDED);
        webhook(second, ProviderEventType.SUCCEEDED);

        assertThat(confirmations(first).getFirst().get("amount").asLong()).isEqualTo(100_000);
        assertThat(confirmations(second).getFirst().get("amount").asLong()).isEqualTo(500_000);
        assertThat(call("GET", "/v1/orders/" + first, null, TOKENS.account(account)).body().get("amount").asLong()).isEqualTo(100_000);
    }

    @Test
    void aBuyerPagesThroughTheirOwnOrders() throws Exception {
        String account = buyer();
        UUID elsewhere = UUID.randomUUID();
        UUID first = newOrder(account, offer(CAMPAIGN, 10_000, 100));
        UUID second = newOrder(account, offer(elsewhere, 10_000, 100));
        UUID third = newOrder(account, offer(CAMPAIGN, 20_000, 200));
        newOrder(buyer(), offer(CAMPAIGN, 10_000, 100));
        String token = TOKENS.account(account);

        Response page = call("GET", "/v1/orders?limit=2", null, token);
        assertThat(orderIds(page)).containsExactly(third, second);
        Response rest = call("GET", "/v1/orders?limit=2&cursor=" + page.body().get("next_cursor").asString(), null, token);
        assertThat(orderIds(rest)).containsExactly(first);
        assertThat(rest.body().path("next_cursor").asString("")).isEmpty();
        assertThat(orderIds(call("GET", "/v1/orders?campaign_id=" + CAMPAIGN, null, token))).containsExactly(third, first);

        assertThat(call("GET", "/v1/orders?cursor=nonsense", null, token).status()).isEqualTo(400);
        assertThat(call("GET", "/v1/orders?limit=101", null, token).status()).isEqualTo(400);
        assertThat(call("GET", "/v1/orders", null, null).status()).isEqualTo(401);
    }

    static List<UUID> orderIds(Response page) {
        assertThat(page.status()).as(String.valueOf(page.body())).isEqualTo(200);
        List<UUID> ids = new ArrayList<>();
        page.body().get("orders").forEach(o -> ids.add(UUID.fromString(o.get("order_id").asString())));
        return ids;
    }

    @Test
    void askingTwiceForTheSamePurchaseYieldsOnePayableOrder() throws Exception {
        String account = buyer();
        PackageOffer o = offer(CAMPAIGN, 50_000, 500);
        List<Callable<UUID>> clicks = java.util.Collections.nCopies(8, () -> newOrder(account, o));
        java.util.Set<UUID> ids = new java.util.HashSet<>();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (var f : pool.invokeAll(clicks)) ids.add(f.get());
        }
        assertThat(ids).hasSize(1);
        UUID first = ids.iterator().next();
        assertThat(newOrder(buyer(), o)).isNotEqualTo(first); // another buyer has their own

        webhook(first, ProviderEventType.SUCCEEDED);
        assertThat(newOrder(account, o)).isNotEqualTo(first); // once paid, buying again is a new purchase
    }

    @Test
    void unpaidCheckoutsDoNotKeepReconciliationFromAPaidOrder() throws Exception {
        PackageOffer o = offer(CAMPAIGN, 10_000, 100);
        for (int i = 0; i < ReconcileOrdersService.BATCH; i++) newOrder(buyer(), o);
        UUID paid = newOrder(buyer(), o);
        provider.recordSilently(paid, ProviderEventType.SUCCEEDED);

        for (int pass = 0; pass < 5 && !state(paid).equals("PAID"); pass++) reconciliation.run();

        assertThat(state(paid)).isEqualTo("PAID");
    }

    @Test
    void webhooksNeedAValidSignature() throws Exception {
        UUID id = newOrder(buyer(), offer(CAMPAIGN, 10_000, 100));
        String body = provider.simulate(id, ProviderEventType.SUCCEEDED, "evt-" + UUID.randomUUID());

        Response none = call("POST", "/v1/webhooks/fake", body, null);
        assertThat(none.status()).isEqualTo(401);
        assertThat(none.code()).isEqualTo("INVALID_SIGNATURE");
        assertThat(call("POST", "/v1/webhooks/fake", body, null, FakePaymentProvider.SIGNATURE_HEADER, "sha256=00").status()).isEqualTo(401);
        // a signature for a different body does not authorize this one
        String other = provider.sign(body.replace("payment.succeeded", "payment.failed"));
        assertThat(call("POST", "/v1/webhooks/fake", body, null, FakePaymentProvider.SIGNATURE_HEADER, other).status()).isEqualTo(401);
        assertThat(state(id)).isEqualTo("PENDING");
        assertThat(jdbc.sql("SELECT count(*) FROM webhook_event WHERE order_id = :id").param("id", id).query(Integer.class).single()).isZero();

        // a correctly signed but malformed body, an unknown provider and an unknown order
        String garbage = "{\"event_id\":\"x\",\"type\":\"payment.exploded\",\"order_id\":\"" + id + "\"}";
        assertThat(call("POST", "/v1/webhooks/fake", garbage, null, FakePaymentProvider.SIGNATURE_HEADER, provider.sign(garbage)).status()).isEqualTo(400);
        assertThat(call("POST", "/v1/webhooks/other", body, null, FakePaymentProvider.SIGNATURE_HEADER, provider.sign(body)).status()).isEqualTo(404);
        UUID ghost = UUID.randomUUID();
        Response unknown = webhook(ghost, ProviderEventType.SUCCEEDED, "evt-ghost");
        assertThat(unknown.status()).isEqualTo(404);
        // the event id was not kept, so the provider's retry can succeed once the order exists
        assertThat(jdbc.sql("SELECT count(*) FROM webhook_event WHERE event_id = 'evt-ghost'").query(Integer.class).single()).isZero();
    }

    @Test
    void ordersNeedAnAccountAndAnOpenPackage() throws Exception {
        PackageOffer o = offer(CAMPAIGN, 10_000, 100);
        String body = "{\"campaign_id\":\"" + CAMPAIGN + "\",\"package_id\":\"" + o.packageId() + "\"}";
        assertThat(call("POST", "/v1/orders", body, null).status()).isEqualTo(401);
        String nonAccount = TOKENS.token("g_x", "GUEST", "GUEST", List.of(), Instant.now().plusSeconds(600));
        assertThat(call("POST", "/v1/orders", body, nonAccount).status()).isEqualTo(401);

        assertThat(order(buyer(), CAMPAIGN, UUID.randomUUID()).code()).isEqualTo("PACKAGE_NOT_FOUND");
        assertThat(order(buyer(), UUID.randomUUID(), o.packageId()).status()).isEqualTo(404); // package of another campaign
        var off = new PackageOffer(UUID.randomUUID(), CAMPAIGN, "Old", 1, "VND", 1, false, true);
        OFFERS.put(off.packageId(), off);
        assertThat(order(buyer(), CAMPAIGN, off.packageId()).code()).isEqualTo("PACKAGE_UNAVAILABLE");
        var closed = new PackageOffer(UUID.randomUUID(), CAMPAIGN, "Closed", 1, "VND", 1, true, false);
        OFFERS.put(closed.packageId(), closed);
        assertThat(order(buyer(), CAMPAIGN, closed.packageId()).code()).isEqualTo("CAMPAIGN_CLOSED");
        assertThat(call("POST", "/v1/orders", "{}", TOKENS.account(buyer())).status()).isEqualTo(400);

        UUID campaign = UUID.randomUUID();
        offer(campaign, 1, 1);
        assertThat(call("GET", "/v1/campaigns/" + campaign + "/packages", null, TOKENS.account(buyer())).body()).hasSize(1);
    }

    @Test
    void reconciliationCatchesUpWithAMissedWebhookAndIsIdempotent() throws Exception {
        UUID paid = newOrder(buyer(), offer(CAMPAIGN, 10_000, 100));
        provider.recordSilently(paid, ProviderEventType.SUCCEEDED); // the provider charged, but no webhook arrived
        UUID untouched = newOrder(buyer(), offer(CAMPAIGN, 10_000, 100)); // the provider knows nothing: stays pending for now

        var first = reconciliation.run();
        assertThat(first.applied()).isGreaterThanOrEqualTo(1);
        assertThat(state(paid)).isEqualTo("PAID");
        assertThat(confirmations(paid)).hasSize(1);
        assertThat(state(untouched)).isEqualTo("PENDING");

        reconciliation.run();
        webhook(paid, ProviderEventType.SUCCEEDED); // the late webhook agrees with what reconciliation found
        assertThat(confirmations(paid)).hasSize(1);

        // an order the provider never heard of for long enough is an abandoned checkout
        jdbc.sql("UPDATE payment_order SET created_at = now() - interval '3 days' WHERE order_id = :id").param("id", untouched).update();
        assertThat(reconciliation.run().abandoned()).isGreaterThanOrEqualTo(1);
        assertThat(state(untouched)).isEqualTo("FAILED");
    }

    @Test
    void anOperatorCanRefundUnspentCreditOfAPaidPurchase() throws Exception {
        UUID id = newOrder(buyer(), offer(CAMPAIGN, 10_000, 1000));
        assertThat(call("POST", "/internal/v1/orders/" + id + "/refund", null, null).status()).isEqualTo(409); // not paid yet
        webhook(id, ProviderEventType.SUCCEEDED);

        refundResult = Optional.empty(); // credit-service has not applied the grant yet
        Response pending = call("POST", "/internal/v1/orders/" + id + "/refund", null, null);
        assertThat(pending.status()).isEqualTo(409);
        assertThat(pending.code()).isEqualTo("GRANT_PENDING");
        assertThat(state(id)).isEqualTo("PAID");

        refundResult = Optional.of(new CreditRefunds.Result(1000, 400)); // 600 were already spent
        Response refunded = call("POST", "/internal/v1/orders/" + id + "/refund", null, null);
        assertThat(refunded.status()).isEqualTo(200);
        assertThat(refunded.body().get("state").asString()).isEqualTo("REFUNDED");
        assertThat(refunded.body().get("refunded_credits").asLong()).isEqualTo(400);
        assertThat(call("POST", "/internal/v1/orders/" + id + "/refund", null, null).status()).isEqualTo(409);
        assertThat(call("POST", "/internal/v1/orders/" + UUID.randomUUID() + "/refund", null, null).status()).isEqualTo(404);
    }

    /** The webhook runs while credit-service answers the refund: a refund that held the order's row lock would block it. */
    @Test
    void aRefundDoesNotHoldTheOrderWhileCreditServiceAnswers() throws Exception {
        UUID id = newOrder(buyer(), offer(CAMPAIGN, 10_000, 1000));
        webhook(id, ProviderEventType.SUCCEEDED);
        refundResult = Optional.of(new CreditRefunds.Result(1000, 400));
        duringRefund = () -> {
            try {
                assertThat(webhook(id, ProviderEventType.DISPUTED).body().get("status").asString()).isEqualTo("applied");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        try {
            Response refunded = call("POST", "/internal/v1/orders/" + id + "/refund", null, null);
            assertThat(refunded.status()).isEqualTo(200);
            assertThat(refunded.body().get("state").asString()).as("the dispute won the state").isEqualTo("DISPUTED");
            assertThat(refunded.body().get("refunded_credits").asLong()).as("the refund is still recorded").isEqualTo(400);
        } finally {
            duringRefund = null;
        }
    }

    @Test
    void theFakeProviderEndpointDeliversThroughTheWebhookPath() throws Exception {
        UUID id = newOrder(buyer(), offer(CAMPAIGN, 10_000, 100));
        Response r = call("POST", "/internal/v1/fake-provider/orders/" + id + "/succeed?eventId=dev-1", null, null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("status").asString()).isEqualTo("applied");
        assertThat(call("POST", "/internal/v1/fake-provider/orders/" + id + "/succeed?eventId=dev-1", null, null).body().get("status").asString()).isEqualTo("duplicate");
        assertThat(confirmations(id)).hasSize(1);
        assertThat(call("POST", "/internal/v1/fake-provider/orders/" + id + "/explode", null, null).status()).isEqualTo(400);
    }
}
