package io.votee.payment.infrastructure.provider;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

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
 * A stand-in for a real provider. Webhooks are signed with HMAC-SHA256 over the raw body
 * (header {@code X-Fake-Signature: sha256=<hex>}). Its idea of each charge is kept in memory so
 * reconciliation has something to compare with; {@link #simulate} plays the provider's side.
 * Body: {@code {"event_id","type":"payment.succeeded|payment.failed|payment.disputed","order_id","occurred_at"}}.
 */
@Component
@ConditionalOnPaymentProvider(FakePaymentProvider.NAME)
public class FakePaymentProvider implements PaymentProvider {
    public static final String NAME = "fake";
    static final String HOSTED_CHECKOUT = "hosted_checkout";
    public static final String SIGNATURE_HEADER = "X-Fake-Signature";

    private final byte[] secret;
    private final ObjectMapper mapper;
    private final Map<UUID, ProviderEventType> charges = new ConcurrentHashMap<>();

    FakePaymentProvider(PaymentProperties props, ObjectMapper mapper) {
        this.secret = props.fakeProviderSecret().getBytes(StandardCharsets.UTF_8);
        this.mapper = mapper;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean supportsCurrency(String currency) {
        return true;
    }

    @Override
    public List<String> methods() {
        return List.of(HOSTED_CHECKOUT);
    }

    @Override
    public CheckoutInstruction checkout(Order order) {
        return new CheckoutInstruction("https://fake-pay.votee.local/checkout/" + order.id(), "GET", Map.of());
    }

    @Override
    public ProviderEvent parseWebhook(Map<String, String> headers, String body) {
        String signature = headers.get(SIGNATURE_HEADER);
        if (signature == null || !MessageDigest.isEqual(sign(body).getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8))) {
            throw new InvalidSignatureException("the webhook signature does not match");
        }
        try {
            JsonNode n = mapper.readTree(body);
            String id = n.path("event_id").asString("");
            if (id.isBlank()) throw new InvalidInputException("event_id is required");
            ProviderEventType type = switch (n.path("type").asString("")) {
                case "payment.succeeded" -> ProviderEventType.SUCCEEDED;
                case "payment.failed" -> ProviderEventType.FAILED;
                case "payment.disputed" -> ProviderEventType.DISPUTED;
                default -> throw new InvalidInputException("unknown event type");
            };
            UUID order = UUID.fromString(n.path("order_id").asString(""));
            Instant at = n.hasNonNull("occurred_at") ? Instant.parse(n.get("occurred_at").asString()) : Instant.now();
            return new ProviderEvent(id, type, order, null, at);
        } catch (InvalidInputException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidInputException("malformed webhook body");
        }
    }

    @Override
    public Optional<ChargeStatus> status(UUID orderId) {
        return Optional.ofNullable(charges.get(orderId)).map(type -> new ChargeStatus(type, null));
    }

    /** Plays the provider: records what happened to the charge and returns the signed webhook body it would send. */
    public String simulate(UUID orderId, ProviderEventType type, String eventId) {
        charges.merge(orderId, type, (old, now) -> now == ProviderEventType.DISPUTED || old != ProviderEventType.DISPUTED ? now : old);
        String name = switch (type) {
            case SUCCEEDED -> "payment.succeeded";
            case FAILED -> "payment.failed";
            case DISPUTED -> "payment.disputed";
        };
        return "{\"event_id\":\"" + eventId + "\",\"type\":\"" + name + "\",\"order_id\":\"" + orderId + "\",\"occurred_at\":\"" + Instant.now() + "\"}";
    }

    /** What the provider records without sending a webhook: reconciliation must find it. */
    public void recordSilently(UUID orderId, ProviderEventType type) {
        charges.put(orderId, type);
    }

    public String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
