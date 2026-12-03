package io.votee.payment.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.transaction.annotation.Transactional;

import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.exception.InvalidInputException;
import io.votee.payment.domain.exception.ProviderUnavailableException;
import io.votee.payment.domain.model.CampaignProviderSetting;
import io.votee.payment.domain.repository.CampaignProviderRepository;

/**
 * Which payment providers a campaign accepts, and which one a new order uses. A provider is open to a campaign when the
 * deployment runs it ({@link PaymentProviders}) and the campaign has not switched it off; a campaign without a setting
 * follows the deployment. The switch only governs new orders: webhooks, reconciliation and refunds of an order go to the
 * provider that order already has, so turning a provider off never strands a payment that is in flight.
 */
public class CampaignProviderService {
    /** The provider and the method a new order will use. */
    public record Choice(PaymentProvider provider, String method) {}

    /** A provider as an administrator sees it for one campaign. {@code overridden} tells whether the campaign has its own setting. */
    public record ProviderView(String provider, boolean enabled, boolean overridden, List<String> methods, String updatedBy,
                               Instant updatedAt) {}

    private final PaymentProviders providers;
    private final CampaignProviderRepository settings;
    private final Clock clock;

    public CampaignProviderService(PaymentProviders providers, CampaignProviderRepository settings, Clock clock) {
        this.providers = providers;
        this.settings = settings;
        this.clock = clock;
    }

    /** The providers a buyer may pick for this campaign. */
    @Transactional(readOnly = true)
    public List<PaymentProvider> open(UUID campaignId) {
        Map<String, CampaignProviderSetting> own = overrides(campaignId);
        return providers.all().stream().filter(p -> isOpen(p, own)).toList();
    }

    /** The provider used when the buyer does not name one; null when the campaign has switched it off. */
    @Transactional(readOnly = true)
    public String defaultProvider(UUID campaignId) {
        return open(campaignId).stream().map(PaymentProvider::name).filter(providers.defaultName()::equals).findFirst().orElse(null);
    }

    /**
     * Picks the provider and method of a new order in {@code currency}. A named provider must be open to the campaign and
     * charge in that currency. Without a name, the default provider is used when it qualifies, else the only one that
     * does; if several qualify and none is the default, the buyer has to choose.
     */
    @Transactional(readOnly = true)
    public Choice choose(UUID campaignId, String currency, String providerName, String method) {
        Map<String, CampaignProviderSetting> own = overrides(campaignId);
        if (providerName != null && !providerName.isBlank()) {
            PaymentProvider provider = providers.get(providerName);
            if (!isOpen(provider, own)) throw new ProviderUnavailableException("payment provider " + providerName + " is not enabled for this campaign");
            if (!provider.supportsCurrency(currency)) throw new ProviderUnavailableException("payment provider " + providerName + " does not charge in " + currency);
            return new Choice(provider, method(provider, method));
        }
        List<PaymentProvider> usable = providers.all().stream().filter(p -> isOpen(p, own) && p.supportsCurrency(currency)).toList();
        if (usable.isEmpty()) throw new ProviderUnavailableException("no payment provider is available for this campaign in " + currency);
        PaymentProvider chosen = usable.stream().filter(p -> p.name().equals(providers.defaultName())).findFirst()
                .or(() -> usable.size() == 1 ? Optional.of(usable.get(0)) : Optional.empty())
                .orElseThrow(() -> new InvalidInputException("provider is required, one of " + usable.stream().map(PaymentProvider::name).toList()));
        return new Choice(chosen, method(chosen, method));
    }

    /** Every provider the deployment runs, with what this campaign says about it. */
    @Transactional(readOnly = true)
    public List<ProviderView> list(UUID campaignId) {
        Map<String, CampaignProviderSetting> own = overrides(campaignId);
        return providers.all().stream().map(p -> view(p, own.get(p.name()))).toList();
    }

    /** Switches a provider on or off for the campaign. Only a provider the deployment runs can be switched. */
    @Transactional
    public ProviderView set(UUID campaignId, String providerName, boolean enabled, String updatedBy) {
        PaymentProvider provider = providers.get(providerName);
        var setting = new CampaignProviderSetting(campaignId, provider.name(), enabled, updatedBy, clock.now());
        settings.upsert(setting);
        return view(provider, setting);
    }

    /** Removes the campaign's own setting, so it follows the deployment again. */
    @Transactional
    public ProviderView clear(UUID campaignId, String providerName) {
        PaymentProvider provider = providers.get(providerName);
        settings.delete(campaignId, provider.name());
        return view(provider, null);
    }

    private Map<String, CampaignProviderSetting> overrides(UUID campaignId) {
        return settings.findByCampaign(campaignId).stream().collect(Collectors.toMap(CampaignProviderSetting::provider, Function.identity()));
    }

    private static boolean isOpen(PaymentProvider provider, Map<String, CampaignProviderSetting> own) {
        CampaignProviderSetting s = own.get(provider.name());
        return s == null || s.enabled();
    }

    private static ProviderView view(PaymentProvider p, CampaignProviderSetting s) {
        return new ProviderView(p.name(), s == null || s.enabled(), s != null, p.methods(),
                s == null ? null : s.updatedBy(), s == null ? null : s.updatedAt());
    }

    private static String method(PaymentProvider provider, String requested) {
        if (requested == null || requested.isBlank()) return provider.methods().get(0);
        if (!provider.methods().contains(requested)) {
            throw new InvalidInputException("payment provider " + provider.name() + " has no method " + requested + ", one of " + provider.methods());
        }
        return requested;
    }
}
