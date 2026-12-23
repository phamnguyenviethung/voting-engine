package io.votee.payment.infrastructure.provider;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.exception.InvalidInputException;
import io.votee.payment.domain.exception.InvalidSignatureException;
import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.infrastructure.config.ConditionalOnPaymentProvider;
import io.votee.payment.infrastructure.config.PaymentProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * SePay Payment Gateway. Checkout is a form POSTed to SePay's checkout host; its {@code signature} is
 * base64(HMAC-SHA256(merchant secret, "name=value" pairs joined by commas, in order, unescaped)). Notifications (IPN)
 * arrive at {@code /v1/webhooks/sepay} and carry the IPN secret in {@code X-Secret-Key}; no body signature exists.
 * Reconciliation reads an order with {@code GET /v1/order/detail/{invoice}} and Basic auth.
 */
@Component
@ConditionalOnPaymentProvider(SepayPaymentProvider.NAME)
public class SepayPaymentProvider implements PaymentProvider {
    public static final String NAME = "sepay";
    static final String HOSTED_CHECKOUT = "hosted_checkout";
    static final String SECRET_HEADER = "X-Secret-Key";

    private static final String CURRENCY = "VND";
    private static final String CAPTURED = "CAPTURED";
    private static final String CANCELLED = "CANCELLED";
    private static final String ORDER_PAID = "ORDER_PAID";
    private static final String TRANSACTION_VOID = "TRANSACTION_VOID";

    private final PaymentProperties.Sepay config;
    private final ObjectMapper mapper;
    private final RestClient http;

    SepayPaymentProvider(PaymentProperties props, ObjectMapper mapper, RestClient.Builder builder) {
        this.config = props.sepay();
        this.mapper = mapper;
        require(config.merchantId(), "merchant-id");
        require(config.secretKey(), "secret-key");
        require(config.ipnSecretKey(), "ipn-secret-key");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.http = builder.baseUrl(config.pgapiUrl()).requestFactory(factory)
                .defaultHeaders(h -> h.setBasicAuth(config.merchantId(), config.secretKey())).build();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean supportsCurrency(String currency) {
        return CURRENCY.equals(currency);
    }

    @Override
    public List<String> methods() {
        return List.of(HOSTED_CHECKOUT);
    }

    @Override
    public CheckoutInstruction checkout(Order order) {
        if (!supportsCurrency(order.currency())) throw new InvalidInputException("SePay only takes VND");
        var fields = new LinkedHashMap<String, String>();
        fields.put("operation", "PURCHASE");
        fields.put("order_invoice_number", order.id().toString());
        fields.put("order_amount", Long.toString(order.amount()));
        fields.put("currency", CURRENCY);
        fields.put("order_description", "Votee order " + order.id());
        fields.put("merchant", config.merchantId());
        String signature = sign(fields);
        fields.put("signature", signature);
        return new CheckoutInstruction(config.checkoutUrl(), "POST", fields);
    }

    @Override
    public ProviderEvent parseWebhook(Map<String, String> headers, String body) {
        String presented = headers.getOrDefault(SECRET_HEADER, "");
        if (!MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), config.ipnSecretKey().getBytes(StandardCharsets.UTF_8))) {
            throw new InvalidSignatureException("the IPN secret does not match");
        }
        try {
            JsonNode n = mapper.readTree(body);
            String type = n.path("notification_type").asString("");
            JsonNode order = n.path("order");
            String transactionId = n.path("transaction").path("id").asString("");
            if (transactionId.isBlank()) throw new InvalidInputException("transaction.id is required");
            ProviderEventType eventType = switch (type) {
                case ORDER_PAID -> {
                    if (!CAPTURED.equals(order.path("order_status").asString(""))) throw new InvalidInputException("ORDER_PAID for an order that is not captured");
                    yield ProviderEventType.SUCCEEDED;
                }
                case TRANSACTION_VOID -> ProviderEventType.DISPUTED;
                default -> throw new InvalidInputException("unsupported notification_type");
            };
            UUID orderId = UUID.fromString(order.path("order_invoice_number").asString(""));
            Instant at = n.hasNonNull("timestamp") ? Instant.ofEpochSecond(n.get("timestamp").asLong()) : Instant.now();
            return new ProviderEvent(type + ":" + transactionId, eventType, orderId, amount(order), at);
        } catch (InvalidInputException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidInputException("malformed webhook body");
        }
    }

    @Override
    public Optional<ChargeStatus> status(UUID orderId) {
        JsonNode body;
        try {
            body = http.get().uri("/v1/order/detail/{invoice}", orderId).retrieve().body(JsonNode.class);
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        }
        JsonNode order = body == null ? mapper.missingNode() : body.path("data");
        // field names from SePay's order-detail documentation, not yet confirmed against a live response
        return switch (order.path("order_status").asString("")) {
            // without a readable amount this throws and the order stays PENDING: an unknown amount must not confirm it
            case CAPTURED -> Optional.of(new ChargeStatus(ProviderEventType.SUCCEEDED, amount(order)));
            case CANCELLED -> Optional.of(new ChargeStatus(ProviderEventType.FAILED, null));
            default -> Optional.empty();
        };
    }

    /** VND has no minor unit; SePay writes the amount with decimals ("99000.00"). */
    private static long amount(JsonNode order) {
        return new BigDecimal(order.path("order_amount").asString("")).longValueExact();
    }

    private String sign(Map<String, String> fields) {
        String payload = fields.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(","));
        return hmacSha256Base64(config.secretKey(), payload);
    }

    private static void require(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("votee.payment.sepay." + property + " is required when votee.payment.provider=sepay");
        }
    }

    private static String hmacSha256Base64(String key, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
