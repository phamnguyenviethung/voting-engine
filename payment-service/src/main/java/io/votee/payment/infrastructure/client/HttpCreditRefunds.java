package io.votee.payment.infrastructure.client;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import io.votee.payment.application.port.CreditRefunds;
import io.votee.payment.domain.exception.GrantPendingException;
import io.votee.payment.infrastructure.config.PaymentProperties;
import io.votee.platform.internal.InternalAuthFilter;
import io.votee.platform.internal.InternalAuthProperties;

/** credit-service's internal refund API (ADR-0012). Idempotent by order id. */
@Component
class HttpCreditRefunds implements CreditRefunds {
    record Body(long granted, long refunded) {}

    private final RestClient http;

    HttpCreditRefunds(PaymentProperties props, InternalAuthProperties internal, RestClient.Builder builder) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.http = builder.baseUrl(props.creditUrl()).defaultHeader(InternalAuthFilter.HEADER, internal.token()).requestFactory(factory).build();
    }

    @Override
    public Result refund(UUID orderId) {
        try {
            Body b = http.post().uri("/internal/v1/refunds").body(Map.of("order_id", orderId.toString())).retrieve().body(Body.class);
            if (b == null) throw new IllegalStateException("empty refund response for order " + orderId);
            return new Result(b.granted(), b.refunded());
        } catch (HttpClientErrorException.NotFound e) {
            throw new GrantPendingException("credit-service has no grant for order " + orderId + " yet");
        }
    }
}
