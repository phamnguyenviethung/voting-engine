package io.votee.payment.infrastructure.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.payment.*}. The fake provider is the only provider for now (ADR-0011); its secret is a
 * development value. Reconciliation compares PENDING orders older than {@code pendingAfter} with the
 * provider and gives up on orders the provider never heard of after {@code abandonAfter}.
 */
@ConfigurationProperties("votee.payment")
public record PaymentProperties(
        String campaignUrl,
        String creditUrl,
        String fakeProviderSecret,
        boolean fakeProviderEnabled,
        Duration pendingAfter,
        Duration abandonAfter,
        boolean reconciliationEnabled,
        Duration reconciliationInterval,
        String paymentEventsTopic) {

    public PaymentProperties {
        campaignUrl = campaignUrl == null ? "http://localhost:8081" : campaignUrl;
        creditUrl = creditUrl == null ? "http://localhost:8082" : creditUrl;
        fakeProviderSecret = fakeProviderSecret == null || fakeProviderSecret.isBlank() ? "development-only-secret" : fakeProviderSecret;
        pendingAfter = pendingAfter == null ? Duration.ofMinutes(15) : pendingAfter;
        abandonAfter = abandonAfter == null ? Duration.ofHours(24) : abandonAfter;
        reconciliationInterval = reconciliationInterval == null ? Duration.ofMinutes(1) : reconciliationInterval;
        paymentEventsTopic = paymentEventsTopic == null ? "votee.payment.payment-events.v1" : paymentEventsTopic;
    }
}
