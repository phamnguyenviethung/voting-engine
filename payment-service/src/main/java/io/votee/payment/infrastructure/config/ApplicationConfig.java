package io.votee.payment.infrastructure.config;

import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.votee.payment.application.CreateOrderService;
import io.votee.payment.application.OrderQueryService;
import io.votee.payment.application.ProviderEventService;
import io.votee.payment.application.ReconcileOrdersService;
import io.votee.payment.application.RefundOrderService;
import io.votee.payment.application.WebhookService;
import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.CreditRefunds;
import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.application.port.PaymentEventPublisher;
import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.repository.DebtRepository;
import io.votee.payment.domain.repository.OrderRepository;
import io.votee.payment.domain.repository.WebhookEventRepository;

/** Composition root: wires the application services (plain classes, no component scanning). */
@Configuration(proxyBeanMethods = false)
class ApplicationConfig {

    @Bean
    CreateOrderService createOrderService(OrderRepository orders, DebtRepository debts, PackageCatalog catalog,
                                          PaymentProvider provider, Clock clock) {
        return new CreateOrderService(orders, debts, catalog, provider, clock);
    }

    @Bean
    ProviderEventService providerEventService(OrderRepository orders, DebtRepository debts, WebhookEventRepository webhooks,
                                              PaymentEventPublisher publisher, Clock clock) {
        return new ProviderEventService(orders, debts, webhooks, publisher, clock);
    }

    @Bean
    WebhookService webhookService(List<PaymentProvider> providers, ProviderEventService events) {
        return new WebhookService(providers, events);
    }

    @Bean
    RefundOrderService refundOrderService(OrderRepository orders, CreditRefunds credit, Clock clock) {
        return new RefundOrderService(orders, credit, clock);
    }

    @Bean
    ReconcileOrdersService reconcileOrdersService(OrderRepository orders, PaymentProvider provider, ProviderEventService events,
                                                  Clock clock, PaymentProperties props) {
        return new ReconcileOrdersService(orders, provider, events, clock, props.pendingAfter(), props.abandonAfter());
    }

    @Bean
    OrderQueryService orderQueryService(OrderRepository orders) {
        return new OrderQueryService(orders);
    }
}
