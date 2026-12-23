package io.votee.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.domain.model.PackageOffer;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.infrastructure.provider.FakePaymentProvider;
import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import io.votee.platform.testing.TestTokens;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The fake and SePay run side by side: an order keeps its provider, and a campaign can switch a provider off for itself. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MultiProviderIntegrationTest {
    static final TestTokens TOKENS = new TestTokens();
    static final String IPN_SECRET = "ipn-secret";
    static final Map<UUID, PackageOffer> OFFERS = new ConcurrentHashMap<>();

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
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("votee.internal.token", () -> TestTokens.INTERNAL_TOKEN);
        r.add("spring.datasource.url", () -> DatabaseFixture.create("payment_multi_test") + "?currentSchema=payment");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("spring.kafka.bootstrap-servers", KafkaFixture::brokers);
        r.add("votee.payment.payment-events-topic", () -> KafkaFixture.topic("payment-events"));
        r.add("votee.outbox.relay-enabled", () -> "false");
        r.add("votee.payment.fake-provider-secret", () -> "test-fake-secret");
        r.add("votee.payment.reconciliation-enabled", () -> "false");
        r.add("votee.auth.jwks", TOKENS::jwks);
        r.add("votee.payment.enabled-providers", () -> "fake,sepay");
        r.add("votee.payment.provider", () -> "fake");
        r.add("votee.payment.sepay.merchant-id", () -> "M123");
        r.add("votee.payment.sepay.secret-key", () -> "test-secret");
        r.add("votee.payment.sepay.ipn-secret-key", () -> IPN_SECRET);
    }

    @Autowired ObjectMapper mapper;
    @Autowired FakePaymentProvider fake;
    @LocalServerPort int port;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void aCampaignListsTheProvidersItAcceptsAndWhichOneIsTheDefault() throws Exception {
        UUID campaign = UUID.randomUUID();

        Response all = call("GET", "/v1/campaigns/" + campaign + "/payment-methods", null, TOKENS.account("a"));
        assertThat(all.status()).isEqualTo(200);
        assertThat(all.body().get("default_provider").asString()).isEqualTo("fake");
        assertThat(names(all.body().get("providers"))).containsExactly("fake", "sepay");
        assertThat(all.body().at("/providers/1/methods/0").asString()).isEqualTo("hosted_checkout");

        // SePay only charges in VND
        Response usd = call("GET", "/v1/campaigns/" + campaign + "/payment-methods?currency=USD", null, TOKENS.account("a"));
        assertThat(names(usd.body().get("providers"))).containsExactly("fake");
    }

    @Test
    void anOrderUsesTheNamedProviderOrElseTheDefaultAndKeepsItForLife() throws Exception {
        UUID campaign = UUID.randomUUID();
        String account = "acc-" + UUID.randomUUID();
        var offer = offer(campaign, "VND");

        Response byDefault = order(account, offer, null, null);
        assertThat(byDefault.status()).isEqualTo(201);
        assertThat(byDefault.body().get("provider").asString()).isEqualTo("fake");
        assertThat(byDefault.body().get("method").asString()).isEqualTo("hosted_checkout");

        Response sepay = order(account, offer, "sepay", "hosted_checkout");
        assertThat(sepay.status()).isEqualTo(201);
        assertThat(sepay.body().get("provider").asString()).isEqualTo("sepay");
        assertThat(sepay.body().get("checkout_url").asString()).isEqualTo("https://pay-sandbox.sepay.vn/v1/checkout/init");

        Response read = call("GET", "/v1/orders/" + sepay.body().get("order_id").asString(), null, TOKENS.account(account));
        assertThat(read.body().get("provider").asString()).isEqualTo("sepay");
    }

    @Test
    void anOrderThatNoProviderCanTakeIsRefused() throws Exception {
        UUID campaign = UUID.randomUUID();
        String account = "acc-" + UUID.randomUUID();

        assertThat(order(account, offer(campaign, "VND"), "stripe", null).code()).isEqualTo("UNKNOWN_PROVIDER");
        assertThat(order(account, offer(campaign, "USD"), "sepay", null).code()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(order(account, offer(campaign, "VND"), "sepay", "qr").code()).isEqualTo("INVALID_REQUEST");
        // without a name, a USD order goes to the provider that charges in USD
        assertThat(order(account, offer(campaign, "USD"), null, null).body().get("provider").asString()).isEqualTo("fake");
    }

    @Test
    void onlyAnAdministratorSwitchesProvidersForACampaign() throws Exception {
        UUID campaign = UUID.randomUUID();
        String path = "/v1/campaigns/" + campaign + "/payment-providers/sepay";

        assertThat(call("PUT", path, "{\"enabled\":false}", TOKENS.account("a")).code()).isEqualTo("ADMIN_REQUIRED");
        assertThat(call("GET", "/v1/campaigns/" + campaign + "/payment-providers", null, TOKENS.account("a")).code()).isEqualTo("ADMIN_REQUIRED");
        assertThat(call("DELETE", path, null, TOKENS.account("a")).code()).isEqualTo("ADMIN_REQUIRED");
        assertThat(call("PUT", path, "{\"enabled\":false}", null).status()).isEqualTo(401);
    }

    @Test
    void aCampaignSwitchesAProviderOffAndOnWithoutAffectingOthers() throws Exception {
        UUID campaign = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        String account = "acc-" + UUID.randomUUID();
        String admin = TOKENS.admin("admin-1");
        String path = "/v1/campaigns/" + campaign + "/payment-providers/sepay";

        Response off = call("PUT", path, "{\"enabled\":false}", admin);
        assertThat(off.status()).isEqualTo(200);
        assertThat(off.body().get("enabled").asBoolean()).isFalse();
        assertThat(off.body().get("overridden").asBoolean()).isTrue();
        assertThat(off.body().get("updated_by").asString()).isEqualTo("admin-1");

        Response list = call("GET", "/v1/campaigns/" + campaign + "/payment-providers", null, admin);
        assertThat(names(list.body())).containsExactly("fake", "sepay");
        assertThat(list.body().at("/0/enabled").asBoolean()).isTrue();
        assertThat(list.body().at("/0/overridden").asBoolean()).isFalse();
        assertThat(list.body().at("/1/enabled").asBoolean()).isFalse();

        assertThat(names(call("GET", "/v1/campaigns/" + campaign + "/payment-methods", null, TOKENS.account(account)).body().get("providers")))
                .containsExactly("fake");
        assertThat(order(account, offer(campaign, "VND"), "sepay", null).code()).isEqualTo("PROVIDER_UNAVAILABLE");
        // another campaign still follows the deployment
        assertThat(order(account, offer(other, "VND"), "sepay", null).status()).isEqualTo(201);

        Response back = call("DELETE", path, null, admin);
        assertThat(back.status()).isEqualTo(200);
        assertThat(back.body().get("enabled").asBoolean()).isTrue();
        assertThat(back.body().get("overridden").asBoolean()).isFalse();
        assertThat(order(account, offer(campaign, "VND"), "sepay", null).status()).isEqualTo(201);
    }

    @Test
    void aProviderTheDeploymentDoesNotRunCannotBeSwitched() throws Exception {
        UUID campaign = UUID.randomUUID();

        assertThat(call("PUT", "/v1/campaigns/" + campaign + "/payment-providers/stripe", "{\"enabled\":true}", TOKENS.admin("admin-1")).code())
                .isEqualTo("UNKNOWN_PROVIDER");
        assertThat(call("PUT", "/v1/campaigns/" + campaign + "/payment-providers/sepay", "{}", TOKENS.admin("admin-1")).status()).isEqualTo(400);
    }

    @Test
    void switchingAProviderOffNeverStrandsAPaymentAlreadyInFlight() throws Exception {
        UUID campaign = UUID.randomUUID();
        String account = "acc-" + UUID.randomUUID();
        UUID orderId = UUID.fromString(order(account, offer(campaign, "VND"), "sepay", null).body().get("order_id").asString());

        assertThat(call("PUT", "/v1/campaigns/" + campaign + "/payment-providers/sepay", "{\"enabled\":false}", TOKENS.admin("admin-1")).status()).isEqualTo(200);

        Response paid = call("POST", "/v1/webhooks/sepay", ipn(orderId, "99000.00", 11), null, "X-Secret-Key", IPN_SECRET);
        assertThat(paid.body().get("status").asString()).isEqualTo("applied");
        assertThat(call("GET", "/v1/orders/" + orderId, null, TOKENS.account(account)).body().get("state").asString()).isEqualTo("PAID");
    }

    @Test
    void aProviderCannotConfirmAnOrderOfAnotherProvider() throws Exception {
        UUID campaign = UUID.randomUUID();
        String account = "acc-" + UUID.randomUUID();
        var offer = offer(campaign, "VND");
        UUID sepayOrder = UUID.fromString(order(account, offer, "sepay", null).body().get("order_id").asString());
        UUID fakeOrder = UUID.fromString(order(account, offer, "fake", null).body().get("order_id").asString());

        // the fake's signature is valid, but the order is SePay's
        String body = fake.simulate(sepayOrder, ProviderEventType.SUCCEEDED, "evt-" + UUID.randomUUID());
        Response forged = call("POST", "/v1/webhooks/fake", body, null, FakePaymentProvider.SIGNATURE_HEADER, fake.sign(body));
        assertThat(forged.code()).isEqualTo("ORDER_NOT_FOUND");
        // and the other way round
        Response crossed = call("POST", "/v1/webhooks/sepay", ipn(fakeOrder, "99000.00", 12), null, "X-Secret-Key", IPN_SECRET);
        assertThat(crossed.code()).isEqualTo("ORDER_NOT_FOUND");

        assertThat(call("GET", "/v1/orders/" + sepayOrder, null, TOKENS.account(account)).body().get("state").asString()).isEqualTo("PENDING");
        assertThat(call("GET", "/v1/orders/" + fakeOrder, null, TOKENS.account(account)).body().get("state").asString()).isEqualTo("PENDING");
    }

    PackageOffer offer(UUID campaign, String currency) {
        var o = new PackageOffer(UUID.randomUUID(), campaign, "Bundle", 99000, currency, 1000, true, true);
        OFFERS.put(o.packageId(), o);
        return o;
    }

    Response order(String account, PackageOffer offer, String provider, String method) throws Exception {
        String body = "{\"campaign_id\":\"" + offer.campaignId() + "\",\"package_id\":\"" + offer.packageId() + "\""
                + (provider == null ? "" : ",\"provider\":\"" + provider + "\"") + (method == null ? "" : ",\"method\":\"" + method + "\"") + "}";
        return call("POST", "/v1/orders", body, TOKENS.account(account));
    }

    static List<String> names(JsonNode array) {
        return array.valueStream().map(n -> n.get("provider").asString()).toList();
    }

    static String ipn(UUID orderId, String amount, long transactionId) {
        return "{\"timestamp\":1767225600,\"notification_type\":\"ORDER_PAID\",\"order\":{\"order_invoice_number\":\"" + orderId
                + "\",\"order_status\":\"CAPTURED\",\"order_amount\":\"" + amount + "\"},\"transaction\":{\"id\":" + transactionId + "}}";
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
        HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()));
    }
}
