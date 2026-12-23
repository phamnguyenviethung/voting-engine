package io.votee.payment.infrastructure.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.votee.payment.domain.exception.InvalidInputException;
import io.votee.payment.domain.exception.InvalidSignatureException;
import io.votee.payment.application.port.PaymentProvider.ChargeStatus;
import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderKind;
import io.votee.payment.domain.model.OrderState;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.infrastructure.config.PaymentProperties;
import tools.jackson.databind.ObjectMapper;

class SepayPaymentProviderTest {
    static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID UNKNOWN = UUID.fromString("00000000-0000-0000-0000-000000000002");
    static final UUID CANCELLED = UUID.fromString("00000000-0000-0000-0000-000000000003");
    static final UUID NO_AMOUNT = UUID.fromString("00000000-0000-0000-0000-000000000004");
    static final String MERCHANT = "M123";
    static final String SECRET_KEY = "test-secret";
    static final String IPN_KEY = "ipn-secret";
    static HttpServer pgapi;
    static SepayPaymentProvider provider;

    @BeforeAll
    static void startFakePgapi() throws IOException {
        pgapi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pgapi.createContext("/", SepayPaymentProviderTest::answer);
        pgapi.start();
        String base = "http://127.0.0.1:" + pgapi.getAddress().getPort();
        var sepay = new PaymentProperties.Sepay(MERCHANT, SECRET_KEY, IPN_KEY, base, null);
        provider = new SepayPaymentProvider(new PaymentProperties(null, null, "sepay", null, null, false, sepay, null, null, false, null, null),
                new ObjectMapper(), RestClient.builder());
    }

    @AfterAll
    static void stopFakePgapi() {
        pgapi.stop(0);
    }

    /** Answers like the order-detail endpoint: JSON under {@code data}, Basic auth required. */
    static void answer(HttpExchange ex) throws IOException {
        String expectedAuth = "Basic " + Base64.getEncoder().encodeToString((MERCHANT + ":" + SECRET_KEY).getBytes(StandardCharsets.UTF_8));
        String path = ex.getRequestURI().getPath();
        int status = 404;
        String body = "{}";
        if (!expectedAuth.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            status = 401;
        } else if (path.equals("/v1/order/detail/" + ORDER)) {
            status = 200;
            body = "{\"data\":{\"order_status\":\"CAPTURED\",\"order_amount\":\"99000.00\"}}";
        } else if (path.equals("/v1/order/detail/" + CANCELLED)) {
            status = 200;
            body = "{\"data\":{\"order_status\":\"CANCELLED\",\"order_amount\":\"99000.00\"}}";
        } else if (path.equals("/v1/order/detail/" + NO_AMOUNT)) {
            status = 200;
            body = "{\"data\":{\"order_status\":\"CAPTURED\"}}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (var out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    static Order order(String currency) {
        return new Order(ORDER, "acc", UUID.randomUUID(), UUID.randomUUID(), OrderKind.PURCHASE, "sepay", "hosted_checkout", 99000, currency, 1000,
                OrderState.PENDING, null, null, 0, Instant.parse("2026-01-01T00:00:00Z"));
    }

    static String ipn(String type, String orderStatus, String amount) {
        return "{\"timestamp\":1767225600,\"notification_type\":\"" + type + "\",\"order\":{\"order_invoice_number\":\"" + ORDER
                + "\",\"order_status\":\"" + orderStatus + "\",\"order_amount\":\"" + amount + "\"},\"transaction\":{\"id\":42}}";
    }

    @Test
    void checkoutIsSignedWithTheMerchantSecretOverTheFieldsInOrder() {
        CheckoutInstruction checkout = provider.checkout(order("VND"));

        assertThat(checkout.url()).isEqualTo("https://pay-sandbox.sepay.vn/v1/checkout/init");
        assertThat(checkout.method()).isEqualTo("POST");
        assertThat(checkout.fields()).containsEntry("merchant", MERCHANT).containsEntry("order_invoice_number", ORDER.toString())
                .containsEntry("order_amount", "99000").containsEntry("currency", "VND");
        // base64(HMAC-SHA256("test-secret", payload)) with the payload built from the fields in order; the value was
        // computed independently with openssl, so it pins the algorithm, not just this code's own output
        assertThat(checkout.fields()).containsEntry("signature", "GJnRccMnkXlSJcLSFiWy2j87TjTIvxubmsOyj9D/CDo=");
    }

    @Test
    void checkoutFieldsStayInTheOrderTheySignedIn() {
        // SePay verifies the signature over the fields in the order they are posted
        assertThat(provider.checkout(order("VND")).fields().keySet()).containsExactly("operation", "order_invoice_number",
                "order_amount", "currency", "order_description", "merchant", "signature");
    }

    @Test
    void checkoutRefusesCurrenciesSePayDoesNotSell() {
        assertThatThrownBy(() -> provider.checkout(order("USD"))).isInstanceOf(InvalidInputException.class);
    }

    @Test
    void ipnWithoutTheIpnSecretIsRejected() {
        String body = ipn("ORDER_PAID", "CAPTURED", "99000.00");
        assertThatThrownBy(() -> provider.parseWebhook(Map.of(), body)).isInstanceOf(InvalidSignatureException.class);
        assertThatThrownBy(() -> provider.parseWebhook(Map.of("X-Secret-Key", "wrong"), body))
                .isInstanceOf(InvalidSignatureException.class);
    }

    @Test
    void paidIpnBecomesASucceededEventWithTheOrderAmount() {
        ProviderEvent event = provider.parseWebhook(Map.of("X-Secret-Key", IPN_KEY), ipn("ORDER_PAID", "CAPTURED", "99000.00"));

        assertThat(event.eventId()).isEqualTo("ORDER_PAID:42");
        assertThat(event.type()).isEqualTo(ProviderEventType.SUCCEEDED);
        assertThat(event.orderId()).isEqualTo(ORDER);
        assertThat(event.amount()).isEqualTo(99000L);
    }

    @Test
    void voidedTransactionBecomesADispute() {
        ProviderEvent event = provider.parseWebhook(Map.of("X-Secret-Key", IPN_KEY), ipn("TRANSACTION_VOID", "CAPTURED", "99000"));

        assertThat(event.eventId()).isEqualTo("TRANSACTION_VOID:42");
        assertThat(event.type()).isEqualTo(ProviderEventType.DISPUTED);
    }

    @Test
    void paidIpnForAnUncapturedOrderIsRefused() {
        assertThatThrownBy(() -> provider.parseWebhook(Map.of("X-Secret-Key", IPN_KEY), ipn("ORDER_PAID", "PENDING", "99000")))
                .isInstanceOf(InvalidInputException.class);
    }

    @Test
    void statusReadsCapturedOrdersAndIgnoresUnknownOnes() {
        assertThat(provider.status(ORDER)).contains(new ChargeStatus(ProviderEventType.SUCCEEDED, 99000L));
        assertThat(provider.status(CANCELLED)).contains(new ChargeStatus(ProviderEventType.FAILED, null));
        assertThat(provider.status(UNKNOWN)).isEmpty();
    }

    @Test
    void aCapturedOrderWithoutAReadableAmountIsNotReportedAsPaid() {
        assertThatThrownBy(() -> provider.status(NO_AMOUNT)).isInstanceOf(NumberFormatException.class);
    }
}
