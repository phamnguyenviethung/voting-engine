package io.votee.payment.infrastructure.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.payment.*}. {@code provider} selects the one active adapter ({@code fake} by default, or
 * {@code sepay} for SePay's sandbox; ADR-0011). The fake's secret is a development value. Reconciliation
 * compares PENDING orders older than {@code pendingAfter} with the provider and gives up on orders the
 * provider never heard of after {@code abandonAfter}.
 */
@ConfigurationProperties("votee.payment")
public record PaymentProperties(
        String campaignUrl,
        String creditUrl,
        String provider,
        String fakeProviderSecret,
        boolean fakeProviderEnabled,
        Sepay sepay,
        Duration pendingAfter,
        Duration abandonAfter,
        boolean reconciliationEnabled,
        Duration reconciliationInterval,
        String paymentEventsTopic) {

    /**
     * SePay Payment Gateway (sandbox by default). The keys come from the SePay dashboard; the IPN secret is the
     * one configured for the IPN endpoint with auth type SECRET_KEY. Empty values are rejected when SePay is active.
     */
    public record Sepay(String merchantId, String secretKey, String ipnSecretKey, String pgapiUrl, String checkoutUrl) {
        public Sepay {
            pgapiUrl = pgapiUrl == null ? "https://pgapi-sandbox.sepay.vn" : pgapiUrl;
            checkoutUrl = checkoutUrl == null ? "https://pay-sandbox.sepay.vn/v1/checkout/init" : checkoutUrl;
        }
    }

    public PaymentProperties {
        campaignUrl = campaignUrl == null ? "http://localhost:8081" : campaignUrl;
        creditUrl = creditUrl == null ? "http://localhost:8082" : creditUrl;
        provider = provider == null || provider.isBlank() ? "fake" : provider;
        fakeProviderSecret = fakeProviderSecret == null || fakeProviderSecret.isBlank() ? "development-only-secret" : fakeProviderSecret;
        sepay = sepay == null ? new Sepay(null, null, null, null, null) : sepay;
        pendingAfter = pendingAfter == null ? Duration.ofMinutes(15) : pendingAfter;
        abandonAfter = abandonAfter == null ? Duration.ofHours(24) : abandonAfter;
        reconciliationInterval = reconciliationInterval == null ? Duration.ofMinutes(1) : reconciliationInterval;
        paymentEventsTopic = paymentEventsTopic == null ? "votee.payment.payment-events.v1" : paymentEventsTopic;
    }
}
