package io.votee.payment.infrastructure.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import io.votee.payment.application.port.CreditRefunds;
import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.domain.exception.GrantPendingException;
import io.votee.platform.testing.DatabaseFixture;
import io.votee.platform.testing.KafkaFixture;
import io.votee.platform.testing.TestTokens;

/**
 * The HTTP adapters against servers that answer the way campaign-service and credit-service do
 * (snake_case JSON): the shapes are the contract between the services.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class HttpClientsContractTest {
    static final TestTokens TOKENS = new TestTokens();
    static final UUID CAMPAIGN = UUID.randomUUID();
    static final UUID PACKAGE = UUID.randomUUID();
    static final AtomicReference<String> CAMPAIGN_STATUS = new AtomicReference<>("ACTIVE");
    static final AtomicReference<String> REFUND_BODY_SEEN = new AtomicReference<>();
    static final HttpServer CAMPAIGN_SERVICE = server(ex -> {
        if (!TestTokens.INTERNAL_TOKEN.equals(ex.getRequestHeaders().getFirst("X-Votee-Internal-Token"))) {
            reply(ex, 401, "{\"error\":{\"code\":\"INTERNAL_TOKEN_REQUIRED\",\"message\":\"x\"}}");
            return;
        }
        String path = ex.getRequestURI().getPath();
        if (path.equals("/internal/v1/campaigns/" + CAMPAIGN + "/packages/" + PACKAGE)) {
            reply(ex, 200, "{\"package_id\":\"" + PACKAGE + "\",\"campaign_id\":\"" + CAMPAIGN + "\",\"name\":\"Starter\",\"price\":99000,"
                    + "\"currency\":\"VND\",\"credits\":1000,\"active\":true,\"campaign_status\":\"" + CAMPAIGN_STATUS.get() + "\"}");
        } else if (path.equals("/internal/v1/campaigns/" + CAMPAIGN + "/packages")) {
            reply(ex, 200, "[{\"package_id\":\"" + PACKAGE + "\",\"campaign_id\":\"" + CAMPAIGN + "\",\"name\":\"Starter\",\"price\":99000,\"currency\":\"VND\","
                    + "\"credits\":1000,\"active\":true},{\"package_id\":\"" + UUID.randomUUID() + "\",\"campaign_id\":\"" + CAMPAIGN
                    + "\",\"name\":\"Old\",\"price\":1,\"currency\":\"VND\",\"credits\":1,\"active\":false}]");
        } else {
            reply(ex, 404, "{\"error\":{\"code\":\"NOT_FOUND\",\"message\":\"x\"}}");
        }
    });
    static final HttpServer CREDIT_SERVICE = server(ex -> {
        if (!TestTokens.INTERNAL_TOKEN.equals(ex.getRequestHeaders().getFirst("X-Votee-Internal-Token"))) {
            reply(ex, 401, "{\"error\":{\"code\":\"INTERNAL_TOKEN_REQUIRED\",\"message\":\"x\"}}");
            return;
        }
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        REFUND_BODY_SEEN.set(body);
        if (body.contains("\"order_id\":\"" + PACKAGE + "\"")) {
            reply(ex, 200, "{\"order_id\":\"" + PACKAGE + "\",\"account_id\":\"a\",\"campaign_id\":\"" + CAMPAIGN + "\",\"granted\":1000,\"refunded\":400,\"created\":true}");
        } else {
            reply(ex, 404, "{\"error\":{\"code\":\"GRANT_NOT_FOUND\",\"message\":\"x\"}}");
        }
    });

    static HttpServer server(com.sun.net.httpserver.HttpHandler handler) {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/", handler);
            s.start();
            return s;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws java.io.IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    @AfterAll
    static void stop() {
        CAMPAIGN_SERVICE.stop(0);
        CREDIT_SERVICE.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> DatabaseFixture.create("payment_clients") + "?currentSchema=payment");
        r.add("spring.datasource.username", DatabaseFixture::user);
        r.add("spring.datasource.password", DatabaseFixture::password);
        r.add("spring.kafka.bootstrap-servers", KafkaFixture::brokers);
        r.add("votee.payment.payment-events-topic", () -> KafkaFixture.topic("payment-events"));
        r.add("votee.payment.campaign-url", () -> "http://127.0.0.1:" + CAMPAIGN_SERVICE.getAddress().getPort());
        r.add("votee.payment.credit-url", () -> "http://127.0.0.1:" + CREDIT_SERVICE.getAddress().getPort());
        r.add("votee.internal.token", () -> TestTokens.INTERNAL_TOKEN);
        r.add("votee.payment.fake-provider-secret", () -> "test-fake-secret");
        r.add("votee.outbox.relay-enabled", () -> "false");
        r.add("votee.payment.reconciliation-enabled", () -> "false");
        r.add("votee.auth.jwks", TOKENS::jwks);
    }

    @Autowired HttpPackageCatalog catalog;
    @Autowired HttpCreditRefunds credit;

    @Test
    void theCatalogReadsCampaignServicesPackages() {
        var offer = catalog.find(CAMPAIGN, PACKAGE).orElseThrow();
        assertThat(offer.price()).isEqualTo(99_000);
        assertThat(offer.currency()).isEqualTo("VND");
        assertThat(offer.credits()).isEqualTo(1000);
        assertThat(offer.active()).isTrue();
        assertThat(offer.campaignOpen()).isTrue();

        assertThat(catalog.find(CAMPAIGN, UUID.randomUUID())).isEmpty(); // 404 is "no such package", not an error
        assertThat(catalog.listActive(CAMPAIGN)).hasSize(1); // the inactive package is not on sale

        for (String closed : new String[] {"DRAFT", "ENDED", "FINALIZING", "FINALIZED", "CERTIFIED", "CANCELLED"}) {
            CAMPAIGN_STATUS.set(closed);
            assertThat(catalog.find(CAMPAIGN, PACKAGE).orElseThrow().campaignOpen()).as(closed).isFalse();
        }
        for (String open : new String[] {"SCHEDULED", "ACTIVE", "PAUSED"}) {
            CAMPAIGN_STATUS.set(open);
            assertThat(catalog.find(CAMPAIGN, PACKAGE).orElseThrow().campaignOpen()).as(open).isTrue();
        }
    }

    @Test
    void creditRefundsSendTheOrderIdAndReadTheAmounts() {
        CreditRefunds.Result result = credit.refund(PACKAGE); // the fake credit-service knows this id as an order
        assertThat(result.granted()).isEqualTo(1000);
        assertThat(result.refunded()).isEqualTo(400);
        assertThat(REFUND_BODY_SEEN.get()).contains("\"order_id\":\"" + PACKAGE + "\"");

        // credit-service answers 404 until the PaymentConfirmed grant has been applied
        assertThatThrownBy(() -> credit.refund(UUID.randomUUID())).isInstanceOf(GrantPendingException.class);
    }
}
