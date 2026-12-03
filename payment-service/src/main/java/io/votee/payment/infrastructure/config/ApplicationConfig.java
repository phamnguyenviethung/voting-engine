package io.votee.payment.infrastructure.config;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.payment.application.CampaignProviderService;
import io.votee.payment.application.CreateOrderService;
import io.votee.payment.application.OrderQueryService;
import io.votee.payment.application.PaymentProviders;
import io.votee.payment.application.ProviderEventService;
import io.votee.payment.application.ReconcileOrdersService;
import io.votee.payment.application.RefundOrderService;
import io.votee.payment.application.WebhookService;
import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.CreditRefunds;
import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.application.port.PaymentEventPublisher;
import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.repository.CampaignProviderRepository;
import io.votee.payment.domain.repository.DebtRepository;
import io.votee.payment.domain.repository.OrderRepository;
import io.votee.payment.domain.repository.WebhookEventRepository;

/** Composition root: wires the application services (plain classes, no component scanning). */
@Configuration(proxyBeanMethods = false)
class ApplicationConfig {

    /** The enabled adapters in the order of {@code votee.payment.enabled-providers}; a name with no adapter stops the start. */
    @Bean
    PaymentProviders paymentProviders(List<PaymentProvider> adapters, PaymentProperties props) {
        Map<String, PaymentProvider> byName = adapters.stream().collect(Collectors.toMap(PaymentProvider::name, Function.identity()));
        List<PaymentProvider> enabled = props.enabledProviders().stream().map(name -> {
            PaymentProvider adapter = byName.get(name);
            if (adapter == null) throw new IllegalStateException("votee.payment.enabled-providers names " + name + ", which has no adapter; known: " + byName.keySet());
            return adapter;
        }).toList();
        return new PaymentProviders(enabled, props.provider());
    }

    @Bean
    CampaignProviderService campaignProviderService(PaymentProviders providers, CampaignProviderRepository settings, Clock clock) {
        return new CampaignProviderService(providers, settings, clock);
    }

    @Bean
    CreateOrderService createOrderService(OrderRepository orders, DebtRepository debts, PackageCatalog catalog,
                                          CampaignProviderService campaignProviders, Clock clock) {
        return new CreateOrderService(orders, debts, catalog, campaignProviders, clock);
    }

    @Bean
    ProviderEventService providerEventService(OrderRepository orders, DebtRepository debts, WebhookEventRepository webhooks,
                                              PaymentEventPublisher publisher, Clock clock) {
        return new ProviderEventService(orders, debts, webhooks, publisher, clock);
    }

    @Bean
    WebhookService webhookService(PaymentProviders providers, ProviderEventService events) {
        return new WebhookService(providers, events);
    }

    @Bean
    RefundOrderService refundOrderService(OrderRepository orders, CreditRefunds credit, Clock clock) {
        return new RefundOrderService(orders, credit, clock);
    }

    @Bean
    ReconcileOrdersService reconcileOrdersService(OrderRepository orders, PaymentProviders providers, ProviderEventService events,
                                                  Clock clock, PaymentProperties props) {
        return new ReconcileOrdersService(orders, providers, events, clock, props.pendingAfter(), props.abandonAfter());
    }

    @Bean
    OrderQueryService orderQueryService(OrderRepository orders) {
        return new OrderQueryService(orders);
    }
}
