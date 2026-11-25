package io.votee.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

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
import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import io.votee.platform.testing.TestTokens;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The SePay adapter inside the running service: checkout as the buyer receives it, and IPN intake over HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SepayPaymentIntegrationTest {
    static final TestTokens TOKENS = new TestTokens();
    static final UUID CAMPAIGN = UUID.randomUUID();
    static final Map<UUID, PackageOffer> OFFERS = new ConcurrentHashMap<>();

    /** campaign-service is replaced by a fake; the HTTP adapter has its own contract test. */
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
        r.add("spring.datasource.url", () -> DatabaseFixture.create("payment_sepay_test") + "?currentSchema=payment");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("spring.kafka.bootstrap-servers", KafkaFixture::brokers);
        r.add("votee.payment.payment-events-topic", () -> KafkaFixture.topic("payment-events"));
        r.add("votee.outbox.relay-enabled", () -> "false");
        r.add("votee.payment.reconciliation-enabled", () -> "false");
        r.add("votee.auth.jwks", TOKENS::jwks);
        r.add("votee.payment.provider", () -> "sepay");
        r.add("votee.payment.sepay.merchant-id", () -> "M123");
        r.add("votee.payment.sepay.secret-key", () -> "test-secret");
        r.add("votee.payment.sepay.ipn-secret-key", () -> "ipn-secret");
    }

    @Autowired ObjectMapper mapper;
    @LocalServerPort int port;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void checkoutIsSignedAndReadBackUnchanged() throws Exception {
        String account = "acc-" + UUID.randomUUID();
        UUID orderId = newOrder(account, 99000);

        Response created = call("GET", "/v1/orders/" + orderId, null, TOKENS.account(account));
        assertThat(created.status()).isEqualTo(200);
        assertThat(created.body().get("checkout_url").asString()).isEqualTo("https://pay-sandbox.sepay.vn/v1/checkout/init");
        assertThat(created.body().get("checkout_method").asString()).isEqualTo("POST");

        JsonNode fields = created.body().get("checkout_fields");
        assertThat(fields.get("merchant").asString()).isEqualTo("M123");
        assertThat(fields.get("order_invoice_number").asString()).isEqualTo(orderId.toString());
        assertThat(fields.get("order_amount").asString()).isEqualTo("99000");
        assertThat(fields.get("signature").asString()).isEqualTo(expectedSignature(fields));
        // the order read back is the order that was signed
        assertThat(fields.propertyNames()).containsExactly("operation", "order_invoice_number", "order_amount", "currency",
                "order_description", "merchant", "signature");
    }

    @Test
    void ipnIsCheckedBySecretHeaderAndOnlyAPaymentForTheOrderAmountConfirmsIt() throws Exception {
        String account = "acc-" + UUID.randomUUID();
        UUID orderId = newOrder(account, 99000);
        String token = TOKENS.account(account);

        String underpaid = ipn(orderId, "98000.00", 7);
        assertThat(call("POST", "/v1/webhooks/sepay", underpaid, null).status()).isEqualTo(401);
        assertThat(call("POST", "/v1/webhooks/sepay", underpaid, null, "X-Secret-Key", "wrong").status()).isEqualTo(401);

        // header names are case-insensitive on the wire
        Response mismatch = call("POST", "/v1/webhooks/sepay", underpaid, null, "x-secret-key", "ipn-secret");
        assertThat(mismatch.status()).isEqualTo(200);
        assertThat(mismatch.body().get("status").asString()).isEqualTo("amount_mismatch");
        assertThat(call("GET", "/v1/orders/" + orderId, null, token).body().get("state").asString()).isEqualTo("PENDING");

        String paid = ipn(orderId, "99000.00", 8);
        assertThat(call("POST", "/v1/webhooks/sepay", paid, null, "X-Secret-Key", "ipn-secret").body().get("status").asString()).isEqualTo("applied");
        assertThat(call("GET", "/v1/orders/" + orderId, null, token).body().get("state").asString()).isEqualTo("PAID");
        assertThat(call("POST", "/v1/webhooks/sepay", paid, null, "X-Secret-Key", "ipn-secret").body().get("status").asString()).isEqualTo("duplicate");
    }

    @Test
    void theFakeProviderEndpointsAreNotServedWhenSePayIsActive() throws Exception {
        // the route is unmapped, so the response is an error (unmapped paths currently surface as 500, not 404)
        assertThat(call("POST", "/internal/v1/fake-provider/orders/" + UUID.randomUUID() + "/succeed", null, null).status())
                .isGreaterThanOrEqualTo(400);
    }

    UUID newOrder(String account, long price) throws Exception {
        var offer = new PackageOffer(UUID.randomUUID(), CAMPAIGN, "Starter", price, "VND", 1000, true, true);
        OFFERS.put(offer.packageId(), offer);
        String body = "{\"campaign_id\":\"" + CAMPAIGN + "\",\"package_id\":\"" + offer.packageId() + "\"}";
        Response r = call("POST", "/v1/orders", body, TOKENS.account(account));
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return UUID.fromString(r.body().get("order_id").asString());
    }

    /** IPN as SePay sends it for a bank-backed order payment. */
    static String ipn(UUID orderId, String amount, long transactionId) {
        return "{\"timestamp\":1767225600,\"notification_type\":\"ORDER_PAID\",\"order\":{\"order_invoice_number\":\"" + orderId
                + "\",\"order_status\":\"CAPTURED\",\"order_amount\":\"" + amount + "\"},\"transaction\":{\"id\":" + transactionId + "}}";
    }

    /** Recomputes the checkout signature from the fields the buyer receives, in the order they are signed. */
    static String expectedSignature(JsonNode f) throws Exception {
        String payload = "operation=" + f.get("operation").asString() + ",order_invoice_number=" + f.get("order_invoice_number").asString()
                + ",order_amount=" + f.get("order_amount").asString() + ",currency=" + f.get("currency").asString()
                + ",order_description=" + f.get("order_description").asString() + ",merchant=" + f.get("merchant").asString();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    record Response(int status, JsonNode body) {}

    Response call(String method, String path, String json, String token, String... headers) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (token != null) req.header("Authorization", "Bearer " + token);
        for (int i = 0; i < headers.length; i += 2) req.header(headers[i], headers[i + 1]);
        if (path.startsWith("/internal/")) req.header("X-Votee-Internal-Token", TestTokens.INTERNAL_TOKEN);
        HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isEmpty() ? null : mapper.readTree(res.body()));
    }
}
