package io.votee.credit.app;

import java.time.Duration;
import java.util.UUID;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Asks Voting Core what happened to the vote attempt behind a reservation. */
@Component
public class ResolutionClient {
    /** Only single-word fields are read, so the default (camelCase) mapper is sufficient. */
    public record Resolution(String outcome, String reason) {}

    private final RestClient http;

    ResolutionClient(CreditProperties props) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.http = RestClient.builder().baseUrl(props.votingInternalUrl()).requestFactory(factory).build();
    }

    public Resolution resolve(UUID reservationKey) {
        return http.get().uri("/internal/v1/vote-attempts/{id}/resolution", reservationKey)
                .retrieve().body(Resolution.class);
    }
}
