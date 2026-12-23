package io.votee.payment.infrastructure.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.payment.*}. {@code enabledProviders} are the payment providers this deployment runs side by side
 * ({@code fake}, {@code sepay} for SePay's sandbox); {@code provider} is the one used when neither the buyer nor the
 * campaign picks (it defaults to the first enabled one, or {@code fake}). A campaign can switch an enabled provider off
 * for itself, never on beyond this list. The fake signs its webhooks with {@code fakeProviderSecret}, which has no default:
 * whoever knows it can confirm orders, so a deployment that runs the fake must bring its own. Reconciliation
 * compares PENDING orders older than {@code pendingAfter} with the provider and gives up on orders the
 * provider never heard of after {@code abandonAfter}.
 */
@ConfigurationProperties("votee.payment")
public record PaymentProperties(
        String campaignUrl,
        String creditUrl,
        String provider,
        List<String> enabledProviders,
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

    /** The enabled providers: the configured list, or just {@code provider} (default {@code fake}) when none is configured. */
    static List<String> enabledProviders(List<String> configured, String provider) {
        List<String> names = configured == null ? List.of() : configured.stream().map(String::trim).filter(n -> !n.isEmpty()).distinct().toList();
        if (!names.isEmpty()) return names;
        return List.of(provider == null || provider.isBlank() ? "fake" : provider.trim());
    }

    public PaymentProperties {
        campaignUrl = campaignUrl == null ? "http://localhost:8081" : campaignUrl;
        creditUrl = creditUrl == null ? "http://localhost:8082" : creditUrl;
        enabledProviders = enabledProviders(enabledProviders, provider);
        provider = provider == null || provider.isBlank() ? enabledProviders.get(0) : provider.trim();
        if (!enabledProviders.contains(provider)) {
            throw new IllegalStateException("votee.payment.provider is " + provider + ", which is not in votee.payment.enabled-providers " + enabledProviders);
        }
        if (enabledProviders.contains("fake") && (fakeProviderSecret == null || fakeProviderSecret.isBlank())) {
            throw new IllegalStateException("votee.payment.fake-provider-secret is required when the fake payment provider is enabled");
        }
        sepay = sepay == null ? new Sepay(null, null, null, null, null) : sepay;
        pendingAfter = pendingAfter == null ? Duration.ofMinutes(15) : pendingAfter;
        abandonAfter = abandonAfter == null ? Duration.ofHours(24) : abandonAfter;
        reconciliationInterval = reconciliationInterval == null ? Duration.ofMinutes(1) : reconciliationInterval;
        paymentEventsTopic = paymentEventsTopic == null ? "votee.payment.payment-events.v1" : paymentEventsTopic;
    }
}
