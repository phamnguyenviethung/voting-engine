package io.votee.credit.infrastructure.client;

import java.time.Duration;
import java.util.UUID;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import io.votee.credit.application.port.AttemptResolutionPort;
import io.votee.credit.infrastructure.config.CreditProperties;
import io.votee.platform.internal.InternalAuthFilter;
import io.votee.platform.internal.InternalAuthProperties;

/** Voting Core's internal resolution endpoint. Any unknown outcome is treated as PENDING. */
@Component
class VotingResolutionClient implements AttemptResolutionPort {
    /** Only single-word fields are read, so the default (camelCase) mapper is sufficient. */
    record ResolutionBody(String outcome, String reason) {}

    private final RestClient http;

    VotingResolutionClient(CreditProperties props, InternalAuthProperties internal) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.http = RestClient.builder().baseUrl(props.votingInternalUrl())
                .defaultHeader(InternalAuthFilter.HEADER, internal.token()).requestFactory(factory).build();
    }

    @Override
    public Resolution resolve(UUID reservationKey) {
        ResolutionBody body = http.get().uri("/internal/v1/vote-attempts/{id}/resolution", reservationKey)
                .retrieve().body(ResolutionBody.class);
        if (body == null) throw new IllegalStateException("empty resolution for " + reservationKey);
        return new Resolution(outcome(body.outcome()), body.reason());
    }

    private static Outcome outcome(String s) {
        if ("CAPTURE".equals(s)) return Outcome.CAPTURE;
        if ("RELEASE".equals(s)) return Outcome.RELEASE;
        return Outcome.PENDING;
    }
}
