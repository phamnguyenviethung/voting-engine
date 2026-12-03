package io.votee.payment.application;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.exception.UnknownProviderException;

/**
 * The payment providers this deployment runs, by name. All of them work side by side: which one charges an order is
 * decided when the order is created and remembered on the order. {@code defaultName} is the one used when neither the
 * buyer nor the campaign narrows the choice.
 */
public class PaymentProviders {
    private final Map<String, PaymentProvider> byName = new LinkedHashMap<>();
    private final String defaultName;

    public PaymentProviders(List<PaymentProvider> providers, String defaultName) {
        for (PaymentProvider p : providers) {
            if (byName.put(p.name(), p) != null) throw new IllegalStateException("two payment providers are named " + p.name());
        }
        if (!byName.containsKey(defaultName)) {
            throw new IllegalStateException("the default payment provider " + defaultName + " is not enabled; enabled: " + byName.keySet());
        }
        this.defaultName = defaultName;
    }

    public Collection<PaymentProvider> all() {
        return byName.values();
    }

    public Optional<PaymentProvider> find(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    public PaymentProvider get(String name) {
        return find(name).orElseThrow(() -> new UnknownProviderException("no payment provider named " + name));
    }

    public String defaultName() {
        return defaultName;
    }
}
