package io.votee.payment.infrastructure.config;

import java.util.List;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Reads the same properties as {@link PaymentProperties}, because conditions are evaluated before that bean exists. */
class PaymentProviderCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String name = (String) metadata.getAnnotationAttributes(ConditionalOnPaymentProvider.class.getName()).get("value");
        Binder binder = Binder.get(context.getEnvironment());
        List<String> enabled = binder.bind("votee.payment.enabled-providers", Bindable.listOf(String.class)).orElse(List.of());
        String provider = binder.bind("votee.payment.provider", String.class).orElse(null);
        return PaymentProperties.enabledProviders(enabled, provider).contains(name);
    }
}
